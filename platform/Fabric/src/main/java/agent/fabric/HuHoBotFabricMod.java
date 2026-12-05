package agent.fabric;

import agent.HuHoBot;
import agent.provider.ChatFormat;
import agent.provider.HExecution;
import agent.provider.Motd;
import agent.provider.PlayerEventFormat;
import agent.tools.Cancelable;
import net.fabricmc.api.DedicatedServerModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.network.ServerPlayerEntity;

import java.io.File;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * HuHoBot Penguin 原生 Fabric 适配器（1.20 ~ 1.21.x）。
 * 复用 common-Bot 全量公共运行时（QQ 客户端、AI Agent、WebUI、存储、远程管理），
 * 这里只做平台原语。核心版本 2.2.0 · 适配层 1.0.0。
 */
public final class HuHoBotFabricMod implements DedicatedServerModInitializer, HuHoBot {

    public static final String CORE_VERSION = "2.2.0";
    public static final String ADAPTER_VERSION = "1.0.0";

    private static HuHoBotFabricMod instance;
    private static volatile MinecraftServer server;
    private final Set<String> players = ConcurrentHashMap.newKeySet();
    private FabricConfigManager configManager;

    public static HuHoBotFabricMod get() { return instance; }
    public static MinecraftServer server() { return server; }

    @Override
    public void onInitializeServer() {
        instance = this;
        if (System.getProperty("java.awt.headless") == null) {
            System.setProperty("java.awt.headless", "true");
        }
        configManager = new FabricConfigManager(this);
        configManager.initialize();
        log_info("HuHoBot Penguin（Fabric 原生版）核心 v" + CORE_VERSION + " · 适配 v" + ADAPTER_VERSION + " 正在加载…");

        // 分支迁移：其它发行版/分支的 jar 直接替换时自动迁移配置并矫正 URL
        agent.migration.BranchMigration.INSTANCE.setFlatYamlLoader( file -> {
            java.util.Properties props = new java.util.Properties();
            try {
                for (String line : java.nio.file.Files.readAllLines(file.toPath())) {
                    String t = line.trim();
                    if (t.isEmpty() || t.startsWith("#")) continue;
                    int c = t.indexOf(':');
                    if (c <= 0) continue;
                    String key = t.substring(0, c).trim();
                    String val = t.substring(c + 1).trim();
                    if (val.length() >= 2 && ((val.startsWith("'") && val.endsWith("'")) || (val.startsWith("\"") && val.endsWith("\"")))) {
                        val = val.substring(1, val.length() - 1);
                    }
                    if (!val.isEmpty()) props.setProperty(key, val);
                }
            } catch (Exception ignored) {}
            java.util.Map<String, String> out = new java.util.LinkedHashMap<>();
            for (java.util.Enumeration<?> e = props.propertyNames(); e.hasMoreElements();) {
                String k = (String) e.nextElement();
                out.put(k, props.getProperty(k));
            }
            return out;
        });
        try {
            agent.migration.BranchMigration.INSTANCE.run(getDataDirectory().getParentFile(), configManager.getConfigFile(), arg -> { log_info(arg); return kotlin.Unit.INSTANCE; });
        } catch (Throwable t) {
            log_warning("分支迁移跳过: " + t.getMessage());
        }

        // 公共运行时：配置、Markdown 模板、WebUI、远程管理、QQ 客户端、OTA 检查
        initializeRuntime();

        ServerLifecycleEvents.SERVER_STARTED.register(srv -> server = srv);
        ServerLifecycleEvents.SERVER_STOPPED.register(srv -> shutdownRuntime());
        ServerPlayConnectionEvents.JOIN.register((handler, sender, srv) -> {
            String p = handler.player.getName().getString();
            players.add(p);
            GameEvents.onJoin(this, p);
        });
        ServerPlayConnectionEvents.DISCONNECT.register((handler, srv) -> {
            String p = handler.player.getName().getString();
            players.remove(p);
            GameEvents.onQuit(this, p);
        });
        ServerMessageEvents.CHAT_MESSAGE.register((message, sender, params) ->
            GameEvents.onChat(this, sender.getName().getString(), message.getContent().getString()));

        log_info("HuHoBot Penguin（Fabric 原生版）已加载；WebUI 端口 " + getWebUiPort());
    }

    /* ───────────────── LoggerProvider ───────────────── */

    @Override public void log_info(String msg) { org.slf4j.LoggerFactory.getLogger("HuHoBotPenguin").info(msg); }
    @Override public void log_warning(String msg) { org.slf4j.LoggerFactory.getLogger("HuHoBotPenguin").warn(msg); }
    @Override public void log_error(String msg) { org.slf4j.LoggerFactory.getLogger("HuHoBotPenguin").error(msg); }
    @Override public void log_debug(String msg) { org.slf4j.LoggerFactory.getLogger("HuHoBotPenguin").debug(msg); }

    /* ───────────────── 配置 ───────────────── */

    @Override public File getConfigFile() { return configManager.getConfigFile(); }
    @Override public String getBotAppId() { return configManager.botAppId(); }
    @Override public String getBotSecret() { return configManager.botSecret(); }
    @Override public String getBotName() { return configManager.botName(); }
    @Override public String getPlatform() { return "Fabric"; }
    @Override public String getPluginVersion() { return CORE_VERSION; }
    @Override public ChatFormat getChatFormat() { return configManager.chatFormat(); }
    @Override public Motd getMotd() { return configManager.motd(); }
    @Override public PlayerEventFormat getPlayerEventFormat() { return configManager.playerEventFormat(); }
    @Override public agent.provider.WhiteList getWhiteList() { return configManager.whiteList(); }
    @Override public java.util.List<String> getFilterRegexList() { return configManager.filterRegexList(); }
    @Override public agent.provider.AdminMode getAdminMode() { return configManager.adminMode(); }
    @Override public java.util.List<String> getAdminList() { return configManager.adminOpenIds(); }
    @Override public java.util.List<String> getGroupOpenIdList() { return configManager.groupOpenIds(); }
    @Override public int getWebUiPort() { return configManager.webUiPort(); }
    @Override public String getWebUiBindAddress() { return configManager.webUiBindAddress(); }
    @Override public void reloadPluginConfig() { configManager.reload(); reloadRuntimeConfig(); }

    /* ───────────────── 命令执行 ───────────────── */

    @Override public HExecution createCommandExecutor() { return new FabricConsoleExecution(); }

    @Override public boolean sendPlayerWarning(String playerName, String message) {
        MinecraftServer srv = server;
        if (srv == null) return false;
        for (ServerPlayerEntity p : srv.getPlayerManager().getPlayerList()) {
            if (p.getName().getString().equals(playerName)) {
                p.sendMessage(net.minecraft.text.Text.literal("§c[消息审核] §f" + message), false);
                return true;
            }
        }
        return false;
    }

    /* ───────────────── 消息广播 ───────────────── */

    @Override public void broadcastMessage(String msg) {
        MinecraftServer srv = server;
        if (srv == null) { log_info(msg); return; }
        srv.getPlayerManager().broadcast(net.minecraft.text.Text.literal(msg), false);
    }

    @Override public void broadcastMessage(String msg, List<String> highlightedPlayers) {
        broadcastMessage(msg);
    }

    /* ───────────────── 调度 ───────────────── */

    @Override public Cancelable submit(Runnable task) {
        MinecraftServer srv = server;
        if (srv == null) { CompletableFuture.runAsync(task); return () -> { }; }
        srv.execute(task);
        return () -> { };
    }

    @Override public Cancelable submitLater(long delay, Runnable task) {
        // 简化：线程 sleep 后在公共池执行（tick 精度非必需）
        long ms = Math.max(0, delay * 50);
        CompletableFuture.delayedExecutor(ms, java.util.concurrent.TimeUnit.MILLISECONDS).execute(task);
        return () -> { };
    }

    @Override public Cancelable submitTimer(long delay, long period, Runnable task) {
        java.util.concurrent.ScheduledExecutorService pool = java.util.concurrent.Executors.newSingleThreadScheduledExecutor();
        pool.scheduleAtFixedRate(task, Math.max(0, delay * 50), Math.max(1, period * 50), java.util.concurrent.TimeUnit.MILLISECONDS);
        return () -> pool.shutdownNow();
    }

    /* ───────────────── 平台数据 ───────────────── */

    @Override public java.util.List<String> getOnlineList() {
        MinecraftServer srv = server;
        if (srv == null) return List.of();
        return srv.getPlayerManager().getPlayerList().stream()
            .map(p -> p.getName().getString()).collect(Collectors.toList());
    }

    public File getDataDirectory() {
        return new File("config", "HuHoBotPenguin");
    }

    private static final class FabricConsoleExecution implements HExecution {
        @Override public String getRawString() { return ""; }
        @Override public CompletableFuture<HExecution> execute(String command) {
            return CompletableFuture.supplyAsync(() -> {
                String out;
                try {
                    MinecraftServer srv = server;
                    if (srv == null) throw new IllegalStateException("服务器尚未就绪");
                    srv.getCommandManager().executeWithPrefix(srv.getCommandSource(), command);
                    out = "已执行";
                } catch (Throwable t) {
                    out = "执行异常: " + t.getMessage();
                }
                final String text = out;
                return new HExecution() {
                    @Override public String getRawString() { return text; }
                    @Override public CompletableFuture<HExecution> execute(String command) {
                        return CompletableFuture.completedFuture(this);
                    }
                };
            });
        }
    }
}
