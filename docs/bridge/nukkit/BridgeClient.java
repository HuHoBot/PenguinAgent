// Nukkit 桥客户端：注册事件并转发到 bot 桥服务器。
import cn.nukkit.event.Listener;
import cn.nukkit.event.player.PlayerJoinEvent;
import cn.nukkit.event.player.PlayerQuitEvent;
import cn.nukkit.event.player.PlayerChatEvent;
import java.io.*;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

public final class BridgeClient implements Listener {
    private static Socket socket;
    public static void start(String host, int port, String token, String serverName) {
        try {
            socket = new Socket(host, port);
            var out = new PrintStream(socket.getOutputStream(), true, StandardCharsets.UTF_8);
            var reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            out.println("{\"type\":\"hello\",\"token\":\"" + token + "\",\"server\":\"" + serverName + "\"}");
            new Thread(() -> { try { while (reader.readLine() != null) {} } catch (IOException ignored) {} }).start();
        } catch (IOException e) { e.printStackTrace(); }
    }
    public static void send(String json) {
        try { if (socket != null && !socket.isClosed())
            new PrintStream(socket.getOutputStream(), true, StandardCharsets.UTF_8).println(json);
        } catch (IOException ignored) {}
    }
}
