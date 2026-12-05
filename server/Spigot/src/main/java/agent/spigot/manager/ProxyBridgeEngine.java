package agent.spigot.manager;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.messaging.Messenger;
import org.bukkit.plugin.messaging.PluginMessageListener;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/** The server-side plugin-message bridge; the original Kotlin object remains the public entrypoint. */
public final class ProxyBridgeEngine {
    private static volatile boolean enabled;
    private static volatile Plugin pluginRef;

    private ProxyBridgeEngine() { }

    public static synchronized void initialize(Plugin plugin, boolean active) {
        shutdown();
        enabled = active;
        pluginRef = plugin;
        if (!active) return;

        try {
            Messenger messenger = plugin.getServer().getMessenger();
            messenger.registerOutgoingPluginChannel(plugin, ProxyBridge.CHANNEL);
            messenger.registerIncomingPluginChannel(plugin, ProxyBridge.CHANNEL, new Incoming());
        } catch (RuntimeException | Error failure) {
            shutdown();
            throw failure;
        }
    }

    public static synchronized void shutdown() {
        Plugin previous = pluginRef;
        boolean registered = enabled;
        enabled = false;
        pluginRef = null;
        if (previous == null || !registered) return;
        try {
            previous.getServer().getMessenger().unregisterOutgoingPluginChannel(previous, ProxyBridge.CHANNEL);
        } catch (Throwable ignored) {
            // A disabled or partially registered plugin must still be allowed to finish shutdown.
        }
        try {
            previous.getServer().getMessenger().unregisterIncomingPluginChannel(previous, ProxyBridge.CHANNEL);
        } catch (Throwable ignored) {
            // Try both sides of the channel even when one unregister operation fails.
        }
    }

    public static boolean isEnabled() { return enabled; }

    /** Game server -> proxy; FoliaScheduler owns the player/region before the message is sent. */
    public static void forwardChat(Player player, String playerName, String message) {
        if (!enabled) return;
        Plugin plugin = pluginRef;
        if (plugin == null) return;
        try {
            byte[] payload = encodeChatPayload(playerName, message);
            FoliaScheduler.forEntity(plugin, player,
                () -> player.sendPluginMessage(plugin, ProxyBridge.CHANNEL, payload));
        } catch (Throwable ignored) {
            // Preserve the original best-effort behavior if a platform or player is unavailable.
        }
    }

    /** JSON wire format consumed by Bungee/Velocity: type=chat, player, message, encoded as UTF-8. */
    public static byte[] encodeChatPayload(String playerName, String message) {
        Map<String, String> payload = new LinkedHashMap<>();
        payload.put("type", "chat");
        payload.put("player", playerName);
        payload.put("message", message);
        return JSON.toJSONString(payload).getBytes(StandardCharsets.UTF_8);
    }

    /** Player-facing text has the same gray prefix as the original plugin-message listener. */
    public static String formatBroadcastMessage(String message) {
        return ChatColor.GRAY.toString() + message;
    }

    /** Proxy -> game server; malformed data, other types and absent messages are ignored. */
    public static String decodeBroadcastMessage(byte[] payload) {
        JSONObject json;
        try {
            json = JSON.parseObject(new String(payload, StandardCharsets.UTF_8));
        } catch (Throwable malformed) {
            return null;
        }
        if (json == null || !"chat".equals(json.getString("type"))) return null;
        return json.getString("message");
    }

    private static final class Incoming implements PluginMessageListener {
        @Override
        public void onPluginMessageReceived(String channel, Player sender, byte[] payload) {
            if (!ProxyBridge.CHANNEL.equals(channel)) return;
            Plugin plugin = pluginRef;
            if (plugin == null) return;
            String message = decodeBroadcastMessage(payload);
            if (message == null) return;
            for (Player target : plugin.getServer().getOnlinePlayers()) {
                FoliaScheduler.forEntity(plugin, target,
                    () -> target.sendMessage(formatBroadcastMessage(message)));
            }
        }
    }
}
