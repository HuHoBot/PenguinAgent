package agent.bootstrap;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.PublicKey;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/** Off-main-thread signed runtime installer with verified last-known-good offline fallback. */
public final class RuntimeInstaller {
    private final HttpTransport http;
    private final VerifiedCache cache;
    private final PublicKey key;
    private final String keyId;
    private final String manifestUrl;
    private final String discoveryUrl;
    private final List<String> ownerServers;
    private final List<String> githubMirrors;
    private final String cfGithubProxy;
    private final Consumer<String> status;

    public RuntimeInstaller(HttpTransport http, VerifiedCache cache, PublicKey key, String keyId,
                            String manifestUrl, String discoveryUrl, List<String> ownerServers,
                            List<String> githubMirrors, String cfGithubProxy, Consumer<String> status) {
        this.http = http;
        this.cache = cache;
        this.key = key;
        this.keyId = keyId;
        this.manifestUrl = SafeHttp.safeUrl(manifestUrl).toString();
        this.discoveryUrl = discoveryUrl == null || discoveryUrl.isBlank() ? ""
            : SafeHttp.safeUrl(discoveryUrl).toString();
        if (ownerServers.size() > 8 || githubMirrors.size() > 4) {
            throw new SecurityException("自定义镜像数量超过启动限制");
        }
        this.ownerServers = List.copyOf(ownerServers);
        this.githubMirrors = List.copyOf(githubMirrors);
        this.cfGithubProxy = cfGithubProxy == null ? "" : cfGithubProxy;
        this.status = status;
    }

    public VerifiedCache.Entry prepare() throws Exception {
        VerifiedCache.Entry previous = cache.accepted(key, keyId, 1);
        boolean previousUsable = false;
        if (previous != null) {
            try {
                Digests.verify(previous.file, previous.manifest.assets.get("spigot"));
                validatePluginJar(previous.file, previous.manifest.version);
                previousUsable = true;
            } catch (Exception damaged) {
                status.accept("旧运行库损坏，仅保留已签名的回滚序号并尝试在线修复");
            }
        }
        try {
            byte[] envelope = http.getBytes(manifestUrl, 100_000);
            SignedManifest proposed = SignedManifest.verify(envelope, key, keyId);
            proposed.requireFresh(Instant.now(), 1);
            cache.requireNotRollback(proposed, previous);
            if (previousUsable && proposed.digest.equals(previous.manifest.digest)) return previous;
            SignedManifest.Asset asset = proposed.assets.get("spigot");
            Path target = cache.assetPath(asset);
            boolean cachedAsset = false;
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                try { Digests.verify(target, asset); cachedAsset = true; }
                catch (SecurityException failed) { status.accept("运行库缓存校验失败，重新下载"); }
            }
            if (!cachedAsset) downloadAsset(proposed, asset);
            validatePluginJar(target, proposed.version);
            cache.accept(envelope, proposed, target);
            return new VerifiedCache.Entry(proposed, target);
        } catch (Exception networkOrSecurity) {
            if (!previousUsable) throw networkOrSecurity;
            status.accept("新版本获取/验证失败，继续使用经校验的本地旧版：" + networkOrSecurity.getMessage());
            return previous;
        }
    }

    private void downloadAsset(SignedManifest manifest, SignedManifest.Asset asset) throws Exception {
        List<String> volunteers = List.of();
        if (!discoveryUrl.isEmpty()) {
            try {
                List<String> listed = MirrorDiscovery.parse(http.getBytes(discoveryUrl, 32_768));
                volunteers = listed.subList(0, Math.min(4, listed.size()));
            }
            catch (Exception e) { status.accept("发现服务不可用，使用固定下载源：" + e.getMessage()); }
        }
        List<MirrorSelector.Mirror> routes = MirrorSelector.candidates(manifest, asset,
            ownerServers, volunteers, githubMirrors, cfGithubProxy);
        List<MirrorSelector.Mirror> ranked = rank(routes);
        Exception failure = new java.io.IOException("没有可用文件服务器");
        long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(2);
        for (MirrorSelector.Mirror mirror : ranked) {
            long remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
            if (remaining <= 0) break;
            Path temp = cache.createTemp();
            try {
                try (OutputStream output = Files.newOutputStream(temp, StandardOpenOption.WRITE,
                        LinkOption.NOFOLLOW_LINKS)) {
                    http.download(mirror.url, output, asset.length, Math.min(45_000, remaining));
                }
                cache.publish(temp, asset); // verifies the streamed bytes, atomic destination, then rehashes.
                status.accept("从 " + mirror.id + " 下载并两次校验通过");
                return;
            } catch (Exception e) {
                failure = e;
                status.accept("文件服务器 " + mirror.id + " 下载/哈希失败，尝试下一节点");
            } finally { Files.deleteIfExists(temp); }
        }
        throw failure;
    }

    private List<MirrorSelector.Mirror> rank(List<MirrorSelector.Mirror> routes) throws Exception {
        if (routes.size() > 64) throw new SecurityException("镜像候选过多");
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(8, Math.max(1, routes.size())), r -> {
            Thread t = new Thread(r, "Penguin-Mirror-Probe");
            t.setDaemon(true);
            return t;
        });
        try {
            Map<MirrorSelector.Mirror, Future<Long>> samples = new HashMap<>();
            for (MirrorSelector.Mirror route : routes) {
                samples.put(route, pool.submit(() -> http.latencyMillis(route.probeUrl)));
            }
            return MirrorSelector.rank(routes, route -> {
                try { return samples.get(route).get(4, TimeUnit.SECONDS); }
                catch (Exception e) { return Long.MAX_VALUE; }
            });
        } finally { pool.shutdownNow(); }
    }

    /** Checks descriptor identity before asking Bukkit to load the verified JAR. */
    static void validatePluginJar(Path file, String expectedVersion) throws Exception {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new SecurityException("运行库并非正常插件文件");
        }
        try (JarFile jar = new JarFile(file.toFile())) {
            int descriptors = 0;
            java.util.Enumeration<JarEntry> entries = jar.entries();
            while (entries.hasMoreElements()) {
                String name = entries.nextElement().getName();
                if ("plugin.yml".equals(name)) descriptors++;
                if ("paper-plugin.yml".equals(name)) {
                    throw new SecurityException("不接受含 Paper 替代入口的运行库");
                }
            }
            JarEntry entry = jar.getJarEntry("plugin.yml");
            if (descriptors != 1 || entry == null || entry.getSize() < 0 || entry.getSize() > 65_536) {
                throw new SecurityException("运行库 plugin.yml 缺失、重复或过大");
            }
            byte[] descriptor;
            try (InputStream input = jar.getInputStream(entry)) {
                descriptor = input.readNBytes(65_537);
            }
            if (descriptor.length > 65_536 || descriptor.length != entry.getSize()) {
                throw new SecurityException("运行库 plugin.yml 长度无效");
            }
            LoaderOptions options = new LoaderOptions();
            options.setAllowDuplicateKeys(false);
            options.setMaxAliasesForCollections(0);
            options.setCodePointLimit(65_536);
            Object parsed = new Yaml(new SafeConstructor(options))
                .load(new String(descriptor, StandardCharsets.UTF_8));
            if (!(parsed instanceof Map<?, ?> fields)
                    || !"HuHoBotPenguin".equals(fields.get("name"))
                    || !expectedVersion.equals(fields.get("version"))
                    || !"agent.spigot.HuHoBotSpigot".equals(fields.get("main"))) {
                throw new SecurityException("运行库名称、版本或入口与预期不一致");
            }
        }
    }
}
