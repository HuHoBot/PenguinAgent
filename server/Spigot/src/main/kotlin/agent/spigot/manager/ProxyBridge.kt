package agent.spigot.manager

import org.bukkit.entity.Player
import org.bukkit.plugin.Plugin

/**
 * 子服 ↔ 代理互通桥（huhobot:bridge 插件消息通道）。
 *
 * 保留 Kotlin object/INSTANCE 和公开方法；未启用时不会注册插件消息通道。
 * 业务逻辑由 Java 引擎执行，玩家相关操作仍经 FoliaScheduler 分发。
 */
object ProxyBridge {
    const val CHANNEL = "huhobot:bridge"

    fun initialize(plugin: Plugin, enabled: Boolean) = ProxyBridgeEngine.initialize(plugin, enabled)

    fun shutdown() = ProxyBridgeEngine.shutdown()

    fun isEnabled(): Boolean = ProxyBridgeEngine.isEnabled()

    /** 子服 → 代理：转发一条游戏聊天。 */
    fun forwardChat(player: Player, playerName: String, message: String) =
        ProxyBridgeEngine.forwardChat(player, playerName, message)
}
