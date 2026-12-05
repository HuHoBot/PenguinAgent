package agent.allay

import agent.QClient
import org.allaymc.api.eventbus.EventHandler
import org.allaymc.api.eventbus.event.player.PlayerChatEvent
import org.allaymc.api.eventbus.event.server.PlayerJoinEvent
import org.allaymc.api.eventbus.event.server.PlayerQuitEvent

/**
 * 游戏事件 → QQ 互通管线（Allay）。
 * Allay 事件走注解注册（EventBus.registerListener 扫描 @EventHandler）。
 */
object GameEvents {

    fun registerAll(bot: HuHoBotAllay) {
        Server_getEventBus().registerListener(bot)
    }

    private fun Server_getEventBus() = org.allaymc.api.server.Server.getInstance().getEventBus()

    @EventHandler
    fun onJoin(event: PlayerJoinEvent) {
        val bot = HuHoBotAllay.instance
        val fmt = bot.getPlayerEventFormat()
        if (!fmt.joinEnabled && !fmt.alwaysForward) return
        bot.activityStore?.let { store ->
            runCatching {
                store.recordJoin(event.getPlayer().getOriginName(), event.getPlayer().getOriginName(), 0, 0.0, "", "")
                store.sessionBegin(event.getPlayer().getOriginName())
            }
        }
        if (QClient.getStarter() != null) QClient.broadcastPlayerJoin(event.getPlayer().getOriginName())
    }

    @EventHandler
    fun onQuit(event: PlayerQuitEvent) {
        val bot = HuHoBotAllay.instance
        val fmt = bot.getPlayerEventFormat()
        if (!fmt.quitEnabled && !fmt.alwaysForward) return
        bot.activityStore?.let { store ->
            runCatching { store.sessionEnd(event.getPlayer().getOriginName()) }
        }
        if (QClient.getStarter() != null) QClient.broadcastPlayerQuit(event.getPlayer().getOriginName())
    }

    @EventHandler
    fun onChat(event: PlayerChatEvent) {
        val bot = HuHoBotAllay.instance
        val fmt = bot.getChatFormat()
        var message = event.getMessage()
        if (fmt.startWith.isNotEmpty() && !message.startsWith(fmt.startWith)) return
        if (fmt.startWith.isNotEmpty()) message = message.removePrefix(fmt.startWith)
        if (fmt.stripColourCodes) {
            message = message.replace(Regex("§."), "").replace(Regex("&[0-9a-fk-orA-FK-OR]"), "")
        }
        if (message.isBlank()) return
        if (QClient.getStarter() != null) {
            QClient.broadcastGameMessage(playerName(event.getPlayer()), message)
        }
    }

    private fun playerName(player: Any): String {
        for (m in arrayOf("getOriginName", "getName")) {
            try {
                val r = player.javaClass.getMethod(m).invoke(player)
                if (r is String && r.isNotEmpty()) return r
            } catch (_: Exception) {}
        }
        return "unknown"
    }
}
