package agent.nukkit

import agent.HuHoBot
import agent.provider.HExecution
import agent.tools.Cancelable
import agent.provider.ChatFormat
import agent.provider.Motd
import agent.provider.PlayerEventFormat
import org.powernukkitx.plugin.Plugin
import org.powernukkitx.plugin.PluginBase
import org.powernukkitx.command.CommandSender
import org.powernukkitx.command.ConsoleCommandSender
import org.powernukkitx.event.EventHandler
import org.powernukkitx.event.Listener
import org.powernukkitx.event.player.PlayerJoinEvent
import org.powernukkitx.event.player.PlayerQuitEvent
import org.powernukkitx.event.player.PlayerChatEvent
import org.powernukkitx.event.player.PlayerDeathEvent
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * HuHoBot 原生 Nukkit / PowerNukkitX 适配器。
 *
 * 复用 common-Bot 全部公共运行时（QQ 客户端、AI Agent、WebUI、存储、远程管理），
 * 这里只做平台原语：日志、配置、调度、命令执行、事件桥接。
 */
class HuHoBotNukkit : PluginBase(), HuHoBot, Listener {

    companion object {
        lateinit var instance: HuHoBotNukkit
            private set
        /** 仓库核心版本（与主插件 HuHoBot-Penguin 一致）。 */
        const val CORE_VERSION = "2.2.0"
        /** Nukkit 平台适配层自身版本（独立演进）。 */
        const val ADAPTER_VERSION = "1.0.0"
    }

    lateinit var configManager: NukkitConfigManager
        private set

    /** 玩家统计存储（玩家信息卡片数据源，全端同构）。 */
    var activityStore: agent.render.ActivityStore? = null
        private set

    override fun onEnable() {
        instance = this
        if (System.getProperty("java.awt.headless") == null) {
            System.setProperty("java.awt.headless", "true")
        }
        configManager = NukkitConfigManager(this)
        configManager.initialize()
        dataFolder.resolve("data").mkdirs()
        log_info("HuHoBot Penguin（Nukkit 原生版）核心 v$CORE_VERSION · 适配 v$ADAPTER_VERSION 正在加载…")
        // 公共运行时：配置、Markdown 模板、WebUI、远程管理、QQ 客户端、OTA 检查
        try {
            initializeRuntime()
        // ── 全端通用功能：玩家统计 / 聊天记录 / 每日群报 / 在线历史 ──
        activityStore = agent.render.ActivityStore(java.io.File(configManager.dataDirectory(), "activity.db")).also { it.start() }
        agent.chatlog.ChatLogStore.configure(configManager.chatlogKeep())
        agent.monitor.DailyReportTask.start(this)
        agent.monitor.OnlineHistoryStore.configure(configManager.dataDirectory().parentFile ?: java.io.File("."))
        } catch (t: Throwable) {
            log_error("公共运行时启动失败，完整堆栈如下：")
            t.printStackTrace()
            throw t
        }
        server.pluginManager.registerEvents(this, this)
        startBridgeServer()
        log_info("HuHoBot Penguin（Nukkit 原生版）已加载；WebUI 端口 " + getWebUiPort())
    }

    override fun onDisable() {
        stopBridgeServer()
        agent.monitor.DailyReportTask.stop()
        agent.monitor.OnlineHistoryStore.closeAsync()
        activityStore?.stop()
        shutdownRuntime()
    }

    /* ───────────────── LoggerProvider ───────────────── */

    override fun log_info(message: String) = logger.info(message)
    override fun log_warning(message: String) = logger.warning(message)
    override fun log_error(message: String) = logger.error(message)
    override fun log_debug(message: String) = logger.debug(message)

    /* ───────────────── 配置 ───────────────── */

    override fun getConfigFile(): File = configManager.configFile

    override fun getBotAppId(): String = configManager.botAppId()
    override fun getBotSecret(): String = configManager.botSecret()
    override fun getBotName(): String = configManager.botName()
    override fun getPlatform(): String = "Nukkit"
    override fun getPluginVersion(): String = CORE_VERSION

    override fun getChatFormat(): ChatFormat = configManager.chatFormat()
    override fun getMotd(): Motd = configManager.motd()
    override fun getPlayerEventFormat(): PlayerEventFormat = configManager.playerEventFormat()
    override fun getWhiteList() = configManager.whiteList()
    override fun getFilterRegexList(): List<String> = configManager.filterRegexList()
    override fun getAdminMode() = configManager.adminMode()
    override fun getAdminList(): List<String> = configManager.adminOpenIds()
    override fun getGroupOpenIdList(): List<String> = configManager.groupOpenIds()
    override fun getCustomCommands() = configManager.customCommands()
    override fun getWebUiPort(): Int = configManager.webUiPort()
    override fun getWebUiBindAddress(): String = configManager.webUiBindAddress()

    override fun reloadPluginConfig() {
        configManager.reload()
        reloadRuntimeConfig()
    }

    /* ───────────────── CommandProvider ───────────────── */

    override fun createCommandExecutor(): HExecution = ConsoleExecution(this)

    override fun sendPlayerWarning(playerName: String, message: String): Boolean {
        val player = server.getOnlinePlayers().values.firstOrNull { it.getName() == playerName } ?: return false
        player.sendMessage("§c[消息审核] §f$message")
        return true
    }

    /* ───────────────── MessageProvider ───────────────── */

    override fun broadcastMessage(msg: String) {
        server.getOnlinePlayers().values.forEach { it.sendMessage(msg) }
        (server as CommandSender).sendMessage(msg)
    }

    override fun broadcastMessage(msg: String, highlightedPlayers: List<String>) {
        server.getOnlinePlayers().values.forEach { player ->
            player.sendMessage(msg)
            // 提示音：PNX 端 Player 无 playSound，先用纯文本高亮
        }
        (server as CommandSender).sendMessage(msg)
    }

    /* ───────────────── SchedulerProvider ───────────────── */

    override fun submit(task: Runnable): Cancelable {
        val handler = server.scheduler.scheduleTask(this, task)
        return object : Cancelable {
            override fun cancel() { handler.cancel() }
        }
    }

    override fun submitLater(delay: Long, task: Runnable): Cancelable {
        val ticks = (delay / 50).toInt().coerceAtLeast(0)
        val handler = server.scheduler.scheduleDelayedTask(task, ticks)
        return object : Cancelable {
            override fun cancel() { handler.cancel() }
        }
    }

    override fun submitTimer(delay: Long, period: Long, task: Runnable): Cancelable {
        val periodTicks = (period / 50).toInt().coerceAtLeast(1)
        val handler = server.scheduler.scheduleRepeatingTask(this, task, periodTicks)
        return object : Cancelable {
            override fun cancel() { handler.cancel() }
        }
    }

    /* ───────────────── 平台数据 ───────────────── */

    override fun getOnlineList(): List<String> =
        server.getOnlinePlayers().values.map { it.getName() }.toMutableList()

    override fun installAddon(fileName: String, bytes: ByteArray): Boolean = runCatching {
        val target = File(dataFolder.parentFile, "HuHoBotPenguin-addons").apply { mkdirs() }
            .resolve(fileName)
        target.writeBytes(bytes)
        true
    }.getOrDefault(false)

    override fun removeAddon(fileName: String): Boolean = runCatching {
        File(dataFolder.parentFile, "HuHoBotPenguin-addons").resolve(fileName).delete()
    }.getOrDefault(false)

    /* ───────────────── /huhobot 管理命令（plugin.yml 声明） ───────────────── */

    override fun onCommand(
        sender: org.powernukkitx.command.CommandSender,
        command: org.powernukkitx.command.Command,
        label: String,
        args: Array<out String>
    ): Boolean {
        when (args.firstOrNull()?.lowercase()) {
            "reload" -> {
                reloadPluginConfig()
                sender.sendMessage("§a[HuHoBot] 配置已重载")
            }
            "status" -> {
                sender.sendMessage("§a[HuHoBot] 核心版本: v$CORE_VERSION（仓库） · Nukkit 适配: v$ADAPTER_VERSION")
                sender.sendMessage("§a[HuHoBot] 在线: " + getOnlineList().size + " 人")
                sender.sendMessage("§a[HuHoBot] WebUI: " + getWebUiBindAddress() + ":" + getWebUiPort())
            }
            else -> sender.sendMessage("§e[HuHoBot] 用法: /huhobot <reload|status>")
        }
        return true
    }

    /* ───────────────── 玩家信息卡片（与 Spigot 端同链路） ───────────────── */

    override fun getPlayerInfoCardImage(playerName: String): ByteArray? = runCatching {
        val store = activityStore ?: return@runCatching null
        val online = runCatching { server.getOnlinePlayers().values.firstOrNull { it.getName() == playerName } }.getOrNull()
        val uuid = online?.getUniqueId()?.toString() ?: store.findUuidByName(playerName)
        // 皮肤：默认皮肤提供器（Steve/Alex 按 uuid 分布）；网络皮肤获取为 Nukkit 端增强项
        val skin = runCatching {
            agent.render.DefaultPlayerSkinProvider.defaultSkin(
                uuid, "1.21")
        }.getOrNull()
        val model = skin?.let { sk ->
            runCatching {
                val renderer = agent.render.PlayerModelRenderer(180, 360)
                if (online != null) {
                    val equipment = runCatching {
                        agent.render.ArmorEquipmentSet.fromDescriptors(buildArmorDescriptors(online))
                    }.getOrNull()
                    val assets = runCatching { agent.render.EquipmentAssetResolver() }.getOrNull()
                    renderer.render(sk, equipment, assets)
                } else renderer.render(sk)
            }.getOrNull()
        }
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
            worldName = online?.getLevel()?.getFolderName().orEmpty(),
            fontFamily = null,
        ))
    }.getOrNull()

    /** 平台侧盔甲描述符构建（Nukkit 物品 → 视觉描述符）。 */
    private fun buildArmorDescriptors(player: org.powernukkitx.Player): Map<agent.render.ArmorSlot, agent.render.ArmorVisualDescriptor> {
        val out = mutableMapOf<agent.render.ArmorSlot, agent.render.ArmorVisualDescriptor>()
        runCatching {
            val inv = player.getInventory()
            val slots = listOf(
                agent.render.ArmorSlot.HEAD to inv.getHelmet(),
                agent.render.ArmorSlot.CHEST to inv.getChestplate(),
                agent.render.ArmorSlot.LEGS to inv.getLeggings(),
                agent.render.ArmorSlot.FEET to inv.getBoots(),
            )
            for ((slot, item) in slots) {
                item ?: continue
                val name = item.getId().toString().lowercase()
                val family = when {
                    name.contains("netherite") -> "netherite"
                    name.contains("diamond") -> "diamond"
                    name.contains("golden") || name.contains("gold") -> "gold"
                    name.contains("iron") -> "iron"
                    name.contains("chain") -> "chainmail"
                    name.contains("leather") -> "leather"
                    name.contains("turtle") -> "turtle_scute"
                    name.contains("copper") -> "copper"
                    else -> continue
                }
                out[slot] = agent.render.ArmorVisualDescriptor(slot, family, null, null, null, false)
            }
        }
        return out
    }

    /* ───────────────── 事件桥接：游戏 → QQ ───────────────── */

    @EventHandler
    fun onJoin(event: PlayerJoinEvent) {
        GameEvents.onJoin(this, event.getPlayer().getName())
    }

    @EventHandler
    fun onQuit(event: PlayerQuitEvent) {
        GameEvents.onQuit(this, event.getPlayer().getName())
    }

    @EventHandler
    fun onChat(event: PlayerChatEvent) {
        if (event.isCancelled()) return
        GameEvents.onChat(this, event.getPlayer().getName(), event.getMessage())
    }

    @EventHandler
    fun onDeath(event: PlayerDeathEvent) {
        GameEvents.onDeath(this, event.getEntity().getName(), event.getDeathMessage()?.text ?: "")
    }
}

/** 控制台命令执行器：把 Agent/WebUI 的命令派发给 Nukkit 命令系统。 */
class ConsoleExecution(private val plugin: HuHoBotNukkit) : HExecution {
    override fun getRawString(): String = ""
    override fun execute(command: String): CompletableFuture<HExecution> =
        CompletableFuture.supplyAsync {
            val output = StringBuilder()
            try {
                val sender: CommandSender = ConsoleCommandSender()
                // PNX executeCommand 返回执行计数；输出由控制台日志呈现
                val n = plugin.server.executeCommand(sender, command.removePrefix("/"))
                output.append(if (n > 0) "已执行（$n）" else "命令未产生效果")
            } catch (t: Throwable) {
                output.append("执行异常: ").append(t.message ?: t.javaClass.simpleName)
            }
            TextOut(output.toString())
        }

    private class TextOut(private val text: String) : HExecution {
        override fun getRawString(): String = text
        override fun execute(command: String): CompletableFuture<HExecution> =
            CompletableFuture.completedFuture(this)
    }
}


