package agentcheck

import agent.spigot.manager.ProxyBridge
import agent.spigot.manager.ProxyBridgeEngine
import com.alibaba.fastjson.JSON
import org.bukkit.ChatColor
import org.bukkit.Server
import org.bukkit.entity.Player
import org.bukkit.plugin.Plugin
import org.bukkit.plugin.messaging.Messenger
import org.bukkit.plugin.messaging.PluginMessageListener
import java.lang.reflect.Proxy
import java.nio.charset.StandardCharsets
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProxyBridgeEngineTest {
    @Test
    fun chatPayloadUsesUtf8AndTheOriginalProxyProtocol() {
        val message = "群里说：\"你好\"\nsecond line"
        val bytes = ProxyBridgeEngine.encodeChatPayload("玩家甲", message)
        val json = JSON.parseObject(String(bytes, StandardCharsets.UTF_8))
        assertEquals(setOf("type", "player", "message"), json.keys)
        assertEquals("chat", json.getString("type"))
        assertEquals("玩家甲", json.getString("player"))
        assertEquals(message, json.getString("message"))
        assertEquals(message, ProxyBridgeEngine.decodeBroadcastMessage(bytes))
        assertEquals(ChatColor.GRAY.toString() + message, ProxyBridgeEngine.formatBroadcastMessage(message))
    }

    @Test
    fun incomingProtocolRejectsMalformedOrUnrelatedMessages() {
        fun decode(json: String) = ProxyBridgeEngine.decodeBroadcastMessage(json.toByteArray(StandardCharsets.UTF_8))
        assertNull(decode("{"))
        assertNull(decode("null"))
        assertNull(decode("{}"))
        assertNull(decode("""{"type":"other","message":"not chat"}"""))
        assertNull(decode("""{"type":"chat"}"""))
        assertEquals("", decode("""{"type":"chat","message":""}"""))
        assertEquals("42", decode("""{"type":"chat","message":42}"""))
    }

    @Test
    fun disabledBridgeRegistersNothingAndEnabledBridgeUnregistersBothChannels() {
        val actions = mutableListOf<String>()
        var listener: PluginMessageListener? = null
        var queriedPlayers = false
        val messenger = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Messenger::class.java)) { _, method, args ->
            actions.add(method.name)
            if (method.name == "registerIncomingPluginChannel") {
                assertEquals(ProxyBridge.CHANNEL, args?.get(1))
                listener = args?.get(2) as PluginMessageListener
            }
            null
        } as Messenger
        val server = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Server::class.java)) { _, method, _ ->
            when (method.name) {
                "getMessenger" -> messenger
                "getOnlinePlayers" -> { queriedPlayers = true; emptyList<Player>() }
                else -> error("Unexpected server call: ${method.name}")
            }
        } as Server
        val plugin = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Plugin::class.java)) { _, method, _ ->
            when (method.name) {
                "getServer" -> server
                else -> error("Unexpected plugin call: ${method.name}")
            }
        } as Plugin
        val player = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Player::class.java)) { _, _, _ -> null } as Player

        ProxyBridge.shutdown()
        try {
            ProxyBridge.initialize(plugin, false)
            assertFalse(ProxyBridge.isEnabled())
            assertTrue(actions.isEmpty(), "disabled mode must not register messaging channels")
            ProxyBridge.forwardChat(player, "ignored", "ignored")
            assertTrue(actions.isEmpty())

            ProxyBridge.initialize(plugin, true)
            assertTrue(ProxyBridge.isEnabled())
            assertEquals(listOf("registerOutgoingPluginChannel", "registerIncomingPluginChannel"), actions)
            assertNotNull(listener).onPluginMessageReceived("other:channel", player,
                """{"type":"chat","message":"ignored"}""".toByteArray(StandardCharsets.UTF_8))
            assertFalse(queriedPlayers, "wrong channels must be ignored before reading online players")
        } finally {
            ProxyBridge.shutdown()
        }
        assertFalse(ProxyBridge.isEnabled())
        assertEquals(listOf("registerOutgoingPluginChannel", "registerIncomingPluginChannel",
            "unregisterOutgoingPluginChannel", "unregisterIncomingPluginChannel"), actions)
    }
}
