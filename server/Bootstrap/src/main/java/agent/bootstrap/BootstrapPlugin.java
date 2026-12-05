package agent.bootstrap;

import java.io.InputStream;
import java.lang.reflect.Method;
import java.security.PublicKey;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;

/** Tiny host-owned entrypoint; untrusted network bytes never reach the host plugin loader. */
public final class BootstrapPlugin extends JavaPlugin {
    private final AtomicBoolean stopped = new AtomicBoolean();
    private ExecutorService worker;
    private volatile Plugin installed;

    /** Immutable host-thread snapshot: Bukkit's mutable YAML configuration is never read on a worker. */
    private record Settings(String dnsMode, String dohUrl, List<String> bootstrapIps,
                            String manifestUrl, String discoveryUrl, List<String> ownerServers,
                            List<String> githubMirrors, String cfGithubProxy, boolean autoEnable) { }

    @Override
    public void onEnable() {
        saveDefaultConfig();
        stopped.set(false);
        Properties trust = new Properties();
        try (InputStream input = getResource("bootstrap-trust.properties")) {
            if (input == null) throw new SecurityException("JAR 缺少内置公钥信息");
            trust.load(input);
            String keyText = trust.getProperty("public-key-x509", "").trim();
            String keyId = trust.getProperty("key-id", "").trim();
            if (keyText.isEmpty() || !keyId.matches("[A-Za-z0-9_-]{1,48}")) {
                throw new SecurityException("发行方公钥尚未内置；引导器拒绝任何远程运行库");
            }
            PublicKey key = SignedManifest.publicKey(keyText);
            if (getServer().getPluginManager().getPlugin("HuHoBotPenguin") != null) {
                getLogger().warning("完整插件已由服务器加载；引导器不再重复加载");
                return;
            }
            Settings settings = new Settings(getConfig().getString("dns.mode", "system"),
                getConfig().getString("dns.doh-url", "https://dns.google/dns-query"),
                List.copyOf(getConfig().getStringList("dns.doh-bootstrap-ips")),
                getConfig().getString("manifest-url", ""), getConfig().getString("discovery-url", ""),
                List.copyOf(getConfig().getStringList("owner-servers")),
                List.copyOf(getConfig().getStringList("github-mirrors")),
                getConfig().getString("cf-github-proxy", ""), getConfig().getBoolean("auto-enable", true));
            worker = Executors.newSingleThreadExecutor(task -> {
                Thread thread = new Thread(task, "Penguin-Signed-Installer");
                thread.setDaemon(true);
                return thread;
            });
            worker.execute(() -> downloadAndActivate(key, keyId, settings));
            getLogger().info("已异步启动签名清单检查，安装期间不会阻塞服务器主线程");
        } catch (Exception e) {
            getLogger().log(Level.SEVERE, "安全引导器未启动：" + e.getMessage());
        }
    }

    private void downloadAndActivate(PublicKey key, String keyId, Settings settings) {
        try {
            SafeHttp http = SafeHttp.create(settings.dnsMode(), settings.dohUrl(), settings.bootstrapIps());
            VerifiedCache cache = new VerifiedCache(getDataFolder().toPath().resolve("verified-runtime"));
            RuntimeInstaller installer = new RuntimeInstaller(http, cache, key, keyId,
                settings.manifestUrl(), settings.discoveryUrl(), settings.ownerServers(),
                settings.githubMirrors(), settings.cfGithubProxy(), message -> getLogger().warning(message));
            VerifiedCache.Entry entry = installer.prepare();
            if (stopped.get()) return;
            getLogger().info("运行库已校验：" + entry.manifest.version + " / "
                + entry.manifest.assets.get("spigot").sha256);
            if (settings.autoEnable()) {
                scheduleHost(() -> activate(entry));
            }
        } catch (Exception e) {
            if (!stopped.get()) getLogger().log(Level.SEVERE, "运行库签名、网络或哈希验证失败；未执行远程代码", e);
        }
    }

    private void scheduleHost(Runnable task) throws Exception {
        // Folia global scheduler is required for lifecycle calls. Paper/Spigot use the main tick scheduler.
        try {
            Method getter = Bukkit.class.getMethod("getGlobalRegionScheduler");
            Object global = getter.invoke(null);
            Method execute = global.getClass().getMethod("execute", Plugin.class, Runnable.class);
            execute.invoke(global, this, task);
        } catch (NoSuchMethodException absent) {
            Bukkit.getScheduler().runTask(this, task);
        }
    }

    private void activate(VerifiedCache.Entry entry) {
        if (stopped.get()) return;
        PluginManager manager = getServer().getPluginManager();
        if (manager.getPlugin("HuHoBotPenguin") != null) {
            getLogger().warning("运行库已存在，跳过重复插件加载");
            return;
        }
        try {
            // loadPlugin creates the real host PluginClassLoader. Do not instantiate JavaPlugin
            // from our own URLClassLoader: Bukkit rejects it, and its APIs would be mis-owned.
            Plugin runtime = manager.loadPlugin(entry.file.toFile());
            if (runtime == null || !"HuHoBotPenguin".equals(runtime.getDescription().getName())) {
                throw new SecurityException("平台未加载签名插件或插件身份不匹配");
            }
            // Paper may already call onLoad inside loadPlugin; do not invoke it twice.
            // The current runtime has no onLoad override; its work starts in onEnable.
            manager.enablePlugin(runtime);
            if (!runtime.isEnabled()) throw new IllegalStateException("平台拒绝启用运行库");
            installed = runtime;
            getLogger().info("已启用验证过的 PenguinAgent 运行库 " + entry.manifest.version);
        } catch (Exception error) {
            getLogger().log(Level.SEVERE, "运行库已验签但平台加载失败；请保留日志并使用原始完整 JAR 排障", error);
        }
    }

    @Override
    public void onDisable() {
        stopped.set(true);
        if (worker != null) worker.shutdownNow();
        Plugin runtime = installed;
        installed = null;
        if (runtime != null && runtime.isEnabled()) {
            getServer().getPluginManager().disablePlugin(runtime);
        }
    }
}
