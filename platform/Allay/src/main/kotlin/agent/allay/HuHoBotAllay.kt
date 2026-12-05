package agent.allay

import agent.HuHoBot
import agent.provider.ChatFormat
import agent.provider.HExecution
import agent.provider.Motd
import agent.provider.PlayerEventFormat
import agent.tools.Cancelable
import org.allaymc.api.plugin.Plugin
import org.allaymc.api.server.Server
import java.io.File
import java.util.concurrent.CompletableFuture

/**
 * HuHoBot 原生 Allay 适配器。
 *
 * 复用 common-Bot 全部公共运行时（QQ 客户端、AI Agent、WebUI、存储、远程管理），
 * 这里只做平台原语：日志、配置、调度、命令执行、事件桥接。
 */
class HuHoBotAllay : Plugin(), HuHoBot {

    companion object {
        lateinit var instance: HuHoBotAllay
            private set
        /** 仓库核心版本（与主插件 HuHoBot-Penguin 一致）。 */
        const val CORE_VERSION = "2.2.0"
        /** Allay 平台适配层自身版本（独立演进）。 */
        const val ADAPTER_VERSION = "1.0.0"
    }

    lateinit var configManager: AllayConfigManager
        private set

    /** 玩家统计存储（玩家信息卡片数据源，全端同构）。 */
    var activityStore: agent.render.ActivityStore? = null
        private set


    override fun onEnable() {
        instance = this
        if (System.getProperty("java.awt.headless") == null) {
            System.setProperty("java.awt.headless", "true")
        }
        configManager = AllayConfigManager(this)
        configManager.initialize()
        // 分支迁移：其它发行版/分支的 jar 直接替换为本分支时，自动迁移配置并矫正 URL
        agent.migration.BranchMigration.flatYamlLoader = { file -> AllayConfigManager.parseYaml(file) }
        runCatching { agent.migration.BranchMigration.run(pluginContainer.dataFolder().toFile(), configManager.configFile) { log_info(it) } }
            .onFailure { log_warning("分支迁移跳过: " + (it.message ?: it.javaClass.simpleName)) }
        log_info("HuHoBot Penguin（Allay 原生版）核心 v" + CORE_VERSION + " · 适配 v" + ADAPTER_VERSION + " 正在加载…")
        // ── 全端通用功能：玩家统计 / 聊天记录 / 每日群报 / 在线历史 ──
        activityStore = agent.render.ActivityStore(java.io.File(configManager.dataDirectory(), "activity.db")).also { it.start() }
        agent.chatlog.ChatLogStore.configure(configManager.chatlogKeep())
        agent.monitor.DailyReportTask.start(this)
        agent.monitor.OnlineHistoryStore.configure(configManager.dataDirectory().parentFile ?: java.io.File("."))

        // 公共运行时：配置、Markdown 模板、WebUI、远程管理、QQ 客户端、OTA 检查
        initializeRuntime()
        activityStore = agent.render.ActivityStore(
            java.io.File(configManager.dataDirectory(), "activity.db")).also { it.start() }
        GameEvents.registerAll(this)
        log_info("HuHoBot Penguin（Allay 原生版）已加载；WebUI 端口 " + getWebUiPort())
    }

    override fun onDisable() {
        activityStore?.stop()
        stopBridgeServer()
        shutdownRuntime()
    }

    /* ───────────────── LoggerProvider ───────────────── */

    override fun log_info(message: String) = getPluginLogger().info(message)
    override fun log_warning(message: String) = getPluginLogger().warn(message)
    override fun log_error(message: String) = getPluginLogger().error(message)
    override fun log_debug(message: String) = getPluginLogger().debug(message)

    /* ───────────────── 配置 ───────────────── */

    override fun getConfigFile(): File = configManager.configFile

    override fun getBotAppId(): String = configManager.botAppId()
    override fun getBotSecret(): String = configManager.botSecret()
    override fun getBotName(): String = configManager.botName()
    override fun getPlatform(): String = "Allay"
    override fun getPluginVersion(): String = CORE_VERSION

    override fun getChatFormat(): ChatFormat = configManager.chatFormat()
    override fun getMotd(): Motd = configManager.motd()
    override fun getPlayerEventFormat(): PlayerEventFormat = configManager.playerEventFormat()
    override fun getWhiteList() = configManager.whiteList()
    override fun getFilterRegexList(): List<String> = configManager.filterRegexList()
    override fun getAdminMode() = configManager.adminMode()
    override fun getAdminList(): List<String> = configManager.adminOpenIds()
    override fun getGroupOpenIdList(): List<String> = configManager.groupOpenIds()
    override fun getWebUiPort(): Int = configManager.webUiPort()
    override fun getWebUiBindAddress(): String = configManager.webUiBindAddress()

    override fun reloadPluginConfig() {
        configManager.reload()
        reloadRuntimeConfig()
    }

    /* ───────────────── CommandProvider ───────────────── */

    override fun createCommandExecutor(): HExecution = AllayConsoleExecution()

    override fun sendPlayerWarning(playerName: String, message: String): Boolean {
        val player = Server.getInstance().getPlayerManager().getPlayers().values
            .firstOrNull { it.getOriginName() == playerName } ?: return false
        runCatching { player.sendMessage("§c[消息审核] §f$message") }
        return true
    }

    /* ───────────────── MessageProvider ───────────────── */

    override fun broadcastMessage(msg: String) {
        Server.getInstance().getPlayerManager().getPlayers().values.forEach { runCatching { it.sendMessage(msg) } }
        Server.getInstance().sendMessage(msg)
    }

    override fun broadcastMessage(msg: String, highlightedPlayers: List<String>) {
        Server.getInstance().getPlayerManager().getPlayers().values.forEach {
            runCatching { it.sendMessage(msg) }
        }
        Server.getInstance().sendMessage(msg)
    }

    /* ───────────────── 玩家信息卡片（与 Spigot 端同链路） ───────────────── */

    override fun getPlayerInfoCardImage(playerName: String): ByteArray? = runCatching {
        val store = activityStore ?: return@runCatching null
        val pm = Server.getInstance().getPlayerManager()
        val online = pm.getPlayers().values.firstOrNull { it.getOriginName() == playerName }
        val uuid = online?.toString() ?: store.findUuidByName(playerName)
        val skin = online?.let { runCatching { agent.render.DefaultPlayerSkinProvider.defaultSkin() }.getOrNull() }
            ?: runCatching { agent.render.DefaultPlayerSkinProvider.defaultSkin() }.getOrNull()
        val model = skin?.let { sk -> runCatching { agent.render.PlayerModelRenderer(180, 360).render(sk) }.getOrNull() }
        val head = skin?.let { sk ->
            runCatching {
                val head0 = sk.image.getSubimage(8, 8, 8, 8)
                val img = java.awt.image.BufferedImage(54, 54, java.awt.image.BufferedImage.TYPE_INT_ARGB)
                val g = img.createGraphics()
                g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR)
                g.drawImage(head0, 0, 0, 54, 54, null); g.dispose(); img
            }.getOrNull()
        }
        agent.render.PlayerInfoCardRenderer.render(store, agent.render.PlayerInfoCardRenderer.Prepared(
            playerName = playerName,
            online = online != null,
            headImage = head,
            modelImage = model,
            worldName = "",
            fontFamily = null,
        ))
    }.getOrNull()

    /* ───────────────── SchedulerProvider（tick = 50ms，Allay 20tps） ───────────────── */

    private val scheduler: org.allaymc.api.scheduler.Scheduler
        get() = Server.getInstance().getScheduler()

    override fun submit(task: Runnable): Cancelable {
        scheduler.scheduleDelayed(this, task, 0)
        return object : agent.tools.Cancelable {
            override fun cancel() { }
        }
    }

    override fun submitLater(delay: Long, task: Runnable): Cancelable {
        val ticks = (delay / 50).toInt().coerceAtLeast(0)
        scheduler.scheduleDelayed(this, task, ticks)
        return object : agent.tools.Cancelable {
            override fun cancel() { }
        }
    }

    override fun submitTimer(delay: Long, period: Long, task: Runnable): Cancelable {
        val periodTicks = (period / 50).toInt().coerceAtLeast(1)
        scheduler.scheduleRepeating(this, task, periodTicks)
        return object : agent.tools.Cancelable {
            override fun cancel() { }
        }
    }

    /* ───────────────── 平台数据 ───────────────── */

    override fun getOnlineList(): List<String> =
        Server.getInstance().getPlayerManager().getPlayers().values
            .map { it.getOriginName() }

    override fun installAddon(fileName: String, bytes: ByteArray): Boolean = runCatching {
        val dir = pluginContainer.dataFolder().resolve("addons").apply { toFile().mkdirs() }
        dir.resolve(fileName).toFile().writeBytes(bytes)
        true
    }.getOrDefault(false)

    override fun removeAddon(fileName: String): Boolean = runCatching {
        pluginContainer.dataFolder().resolve("addons").resolve(fileName).toFile().delete()
    }.getOrDefault(false)
}

/** 控制台命令执行器：反射调用 Allay CommandRegistry。 */
class AllayConsoleExecution : HExecution {
    override fun getRawString(): String = ""
    override fun execute(command: String): CompletableFuture<HExecution> =
        CompletableFuture.supplyAsync {
            val output = StringBuilder()
            try {
                val registry = findCommandRegistry()
                    ?: throw IllegalStateException("找不到 CommandRegistry")
                val sender = Server.getInstance()
                val m = registry.javaClass.methods.first {
                    it.name == "execute" && it.parameterCount == 2
                }
                m.invoke(registry, sender, command.removePrefix("/"))
                output.append("已执行")
            } catch (t: Throwable) {
                output.append("执行异常: ").append(t.message ?: t.javaClass.simpleName)
            }
            TextOut(output.toString())
        }

    private fun findCommandRegistry(): Any? {
        try {
            val server = Server.getInstance()
            for (m in server.javaClass.methods) {
                if (m.parameterCount == 0 && m.returnType.name.contains("CommandRegistry")) {
                    return m.invoke(server)
                }
            }
            return Class.forName("org.allaymc.api.command.CommandRegistry")
                .getMethod("getInstance").invoke(null)
        } catch (t: Throwable) {
            return null
        }
    }

    private class TextOut(private val text: String) : HExecution {
        override fun getRawString(): String = text
        override fun execute(command: String): CompletableFuture<HExecution> =
            CompletableFuture.completedFuture(this)
    }
}

