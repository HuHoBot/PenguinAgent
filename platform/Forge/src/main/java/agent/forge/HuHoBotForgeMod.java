package agent.forge;

import agent.HuHoBot;
import agent.provider.ChatFormat;
import agent.provider.HExecution;
import agent.provider.Motd;
import agent.provider.PlayerEventFormat;
import agent.tools.Cancelable;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStartingEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.io.File;
import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * HuHoBot Penguin 原生 Forge 适配器（1.20.1 ~ 1.21.x，Forge 47+）。
 * 复用 common-Bot 全量公共运行时；玩家名/聊天文本走反射读取，跨版本稳定。
 * 核心版本 2.2.0 · 适配层 1.0.0。
 */
@Mod("huhobotpenguin")
public final class HuHoBotForgeMod implements HuHoBot {

    public static final String CORE_VERSION = "2.2.0";
    public static final String ADAPTER_VERSION = "1.0.0";

    private static HuHoBotForgeMod instance;
    public agent.render.ActivityStore activityStore;
    private static volatile Object mcServer;
    private ForgeConfigManager configManager;

    public static HuHoBotForgeMod get() { return instance; }

    public HuHoBotForgeMod() {
        instance = this;
        MinecraftForge.EVENT_BUS.register(this);
    }

    @SubscribeEvent
    public void onServerStart(ServerStartingEvent e) {
        try { mcServer = e.getClass().getMethod("getServer").invoke(e); } catch (Exception ignored) {}
        if (System.getProperty("java.awt.headless") == null) {
            System.setProperty("java.awt.headless", "true");
        }
        configManager = new ForgeConfigManager(this);
        configManager.initialize();
        // ── 全端通用：玩家统计 / 聊天记录 / 每日群报 / 在线历史 ──
        activityStore = new agent.render.ActivityStore(new java.io.File(configManager.dataDirectory(), "activity.db"));
        activityStore.start();
        agent.chatlog.ChatLogStore.INSTANCE.configure(configManager.chatlogKeep());
        agent.monitor.DailyReportTask.INSTANCE.start(this);
        agent.monitor.OnlineHistoryStore.INSTANCE.configure(configManager.dataDirectory().getParentFile());
        log_info("HuHoBot Penguin（Forge 原生版）核心 v" + CORE_VERSION + " · 适配 v" + ADAPTER_VERSION + " 正在加载…");

        // 分支迁移
        agent.migration.BranchMigration.INSTANCE.setFlatYamlLoader(file -> {
            try { return ForgeConfigManager.parseYaml(file); }
            catch (java.io.IOException ex) { return java.util.Map.of(); }
        });
        try {
            agent.migration.BranchMigration.INSTANCE.run(getDataDirectory().getParentFile(), configManager.getConfigFile(),
                arg -> { log_info(arg); return kotlin.Unit.INSTANCE; });
        } catch (Throwable t) {
            log_warning("分支迁移跳过: " + t.getMessage());
        }

        // 公共运行时
        initializeRuntime();
        log_info("HuHoBot Penguin（Forge 原生版）已加载；WebUI 端口 " + getWebUiPort());
    }

    @SubscribeEvent
    public void onServerStop(ServerStoppingEvent e) { shutdownRuntime(); }

    @SubscribeEvent
    public void onChat(net.minecraftforge.event.ServerChatEvent e) {
        String name = String.valueOf(ForgeReflect.call(e, "getUsername", "unknown"));
        String text = String.valueOf(ForgeReflect.firstNonNull(
            ForgeReflect.call(e, "getRawText"), ForgeReflect.call(e, "getMessage")));
        GameEvents.onChat(this, name, text);
    }

    @SubscribeEvent
    public void onJoin(PlayerEvent.PlayerLoggedInEvent e) {
        GameEvents.onJoin(this, ForgeReflect.entityName(e));
    }

    @SubscribeEvent
    public void onQuit(PlayerEvent.PlayerLoggedOutEvent e) {
        GameEvents.onQuit(this, ForgeReflect.entityName(e));
    }

    /* ───────────────── 玩家信息卡片 ───────────────── */

@Override public byte[] getPlayerInfoCardImage(String playerName) {
        try {
            agent.render.ActivityStore store = activityStore;
            if (store == null) return null;
            String uuid = store.findUuidByName(playerName);
            if (uuid == null) return null;
            agent.render.PlayerSkin skin = null;
            try { skin = agent.render.DefaultPlayerSkinProvider.INSTANCE.defaultSkin(uuid, "1.21"); } catch (Throwable ignored) {}
            java.awt.image.BufferedImage model = null;
            if (skin != null) { try { model = new agent.render.PlayerModelRenderer(180, 360).render(skin); } catch (Throwable ignored) {} }
            java.awt.image.BufferedImage head = null;
            if (skin != null) { try {
                java.awt.image.BufferedImage h = skin.getImage().getSubimage(8, 8, 8, 8);
                head = new java.awt.image.BufferedImage(54, 54, java.awt.image.BufferedImage.TYPE_INT_ARGB);
                java.awt.Graphics2D g = head.createGraphics();
                g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
                g.drawImage(h, 0, 0, 54, 54, null); g.dispose();
            } catch (Throwable ignored) {} }
            return agent.render.PlayerInfoCardRenderer.INSTANCE.render(store,
                new agent.render.PlayerInfoCardRenderer.Prepared(playerName, false, head, model));
        } catch (Throwable t) {
            return null;
        }
    }

    private Boolean online(String playerName) { return null; }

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
    @Override public String getPlatform() { return "Forge"; }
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

    /* ───────────────── 命令执行（反射，跨版本稳定） ───────────────── */

    @Override public HExecution createCommandExecutor() { return new ForgeConsoleExecution(); }

    @Override public boolean sendPlayerWarning(String playerName, String message) {
        Object srv = mcServer;
        if (srv == null) return false;
        try {
            Object pm = srv.getClass().getMethod("getPlayerList").invoke(srv);
            Object player = pm.getClass().getMethod("getPlayerByName", String.class).invoke(pm, playerName);
            if (player == null) return false;
            player.getClass().getMethod("sendMessage", String.class).invoke(player, "§c[消息审核] §f" + message);
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    /* ───────────────── 消息广播（反射） ───────────────── */

    @Override public void broadcastMessage(String msg) {
        Object srv = mcServer;
        if (srv == null) { log_info(msg); return; }
        try {
            Object list = srv.getClass().getMethod("getPlayerList").invoke(srv);
            list.getClass().getMethod("broadcastMessage", String.class).invoke(list, msg);
        } catch (Exception ignored) {}
        log_info(msg);
    }

    @Override public void broadcastMessage(String msg, List<String> highlightedPlayers) { broadcastMessage(msg); }

    /* ───────────────── 调度（公共池，tick 换算 50ms） ───────────────── */

    @Override public Cancelable submit(Runnable task) {
        Object srv = mcServer;
        if (srv != null) {
            try { srv.getClass().getMethod("execute", Runnable.class).invoke(srv, task); return () -> { }; }
            catch (Exception ignored) {}
        }
        CompletableFuture.runAsync(task);
        return () -> { };
    }

    @Override public Cancelable submitLater(long delay, Runnable task) {
        CompletableFuture.delayedExecutor(Math.max(0, delay * 50), java.util.concurrent.TimeUnit.MILLISECONDS).execute(task);
        return () -> { };
    }

    @Override public Cancelable submitTimer(long delay, long period, Runnable task) {
        var pool = java.util.concurrent.Executors.newSingleThreadScheduledExecutor();
        pool.scheduleAtFixedRate(task, Math.max(0, delay * 50), Math.max(1, period * 50), java.util.concurrent.TimeUnit.MILLISECONDS);
        return () -> pool.shutdownNow();
    }

    /* ───────────────── 平台数据 ───────────────── */

    @Override public java.util.List<String> getOnlineList() {
        Object srv = mcServer;
        if (srv == null) return List.of();
        try {
            Object list = srv.getClass().getMethod("getPlayerList").invoke(srv);
            Object names = list.getClass().getMethod("getOnlinePlayers").invoke(list);
            if (names instanceof java.util.Collection<?> col) {
                return col.stream().map(o -> {
                    try { return String.valueOf(o.getClass().getMethod("getName").invoke(o)); }
                    catch (Exception ex) { return "unknown"; }
                }).collect(java.util.stream.Collectors.toList());
            }
        } catch (Exception ignored) {}
        return List.of();
    }

    public File getDataDirectory() { return new File(".", "config/HuHoBotPenguin"); }

    /** 控制台命令执行器（反射）。 */
    private static final class ForgeConsoleExecution implements HExecution {
        @Override public String getRawString() { return ""; }
        @Override public CompletableFuture<HExecution> execute(String command) {
            return CompletableFuture.supplyAsync(() -> {
                String out;
                try {
                    Object srv = mcServer;
                    if (srv == null) throw new IllegalStateException("服务器尚未就绪");
                    Object dispatcher = srv.getClass().getMethod("getCommands").invoke(srv);
                    Object stack = srv.getClass().getMethod("createCommandSourceStack").invoke(srv);
                    Method perform = null;
                    for (Method m : dispatcher.getClass().getMethods()) {
                        if (m.getName().equals("performPrefixedCommand") && m.getParameterCount() == 2) { perform = m; break; }
                    }
                    if (perform == null) throw new IllegalStateException("服务器版本不支持 performPrefixedCommand");
                    perform.invoke(dispatcher, stack, command);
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
