package agent.nukkit

import agent.QClient

/**
 * 游戏事件 → QQ 互通管线。
 * 格式化口径与 Spigot 版一致（chat-format / player-events.* 配置）。
 */
object GameEvents {

    fun onJoin(bot: HuHoBotNukkit, playerName: String) {
        val fmt = bot.getPlayerEventFormat()
        if (!fmt.joinEnabled && !fmt.alwaysForward) return
        agent.monitor.OnlineHistoryStore.record(1)
        if (QClient.getStarter() != null) QClient.broadcastPlayerJoin(playerName)
    }

    fun onQuit(bot: HuHoBotNukkit, playerName: String) {
        val fmt = bot.getPlayerEventFormat()
        if (!fmt.quitEnabled && !fmt.alwaysForward) return
        agent.monitor.OnlineHistoryStore.record(-1)
        if (QClient.getStarter() != null) QClient.broadcastPlayerQuit(playerName)
    }

    fun onChat(bot: HuHoBotNukkit, playerName: String, rawMessage: String) {
        val fmt = bot.getChatFormat()
        var message = rawMessage
        if (fmt.startWith.isNotEmpty() && !message.startsWith(fmt.startWith)) return
        if (fmt.startWith.isNotEmpty()) message = message.removePrefix(fmt.startWith)
        if (fmt.stripColourCodes) {
            message = message.replace(Regex("§."), "").replace(Regex("&[0-9a-fk-orA-FK-OR]"), "")
        }
        if (message.isBlank()) return
        agent.chatlog.ChatLogStore.record(agent.chatlog.ChatLogStore.Entry(playerName, playerName, message, System.currentTimeMillis()))
        if (QClient.getStarter() != null) QClient.broadcastGameMessage(playerName, message)
    }

    fun onDeath(bot: HuHoBotNukkit, playerName: String, deathMessage: String) {
        val fmt = bot.getPlayerEventFormat()
        if (!fmt.deathEnabled) return
        // PNX 的死亡消息多为翻译键；这里尽力使用原文，其余交给通用格式
        val message = deathMessage.ifBlank { "死亡了" }
        if (QClient.getStarter() != null) {
            QClient.broadcastPlayerDeath(
                playerName,
                message,
                killerName = null,
                pluginDeathMessage = null
            )
        }
    }
}
