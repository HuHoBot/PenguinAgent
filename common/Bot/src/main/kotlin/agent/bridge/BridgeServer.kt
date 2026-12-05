package agent.bridge

import com.alibaba.fastjson.JSON
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 跨服务端桥接服务器：让 Nukkit / Allay / Forge / Fabric / PMMP 等任意服务端
 * 通过一个轻量桥客户端接入本插件的 QQ 互通（聊天 / 进出服事件）。
 *
 * 协议：TCP + JSON Lines（每行一个 JSON 对象，UTF-8）。
 *   客户端首行：{"type":"hello","token":"<令牌>","server":"<名称>"}
 *   客户端事件：{"type":"chat","player":"X","message":"..."}
 *              {"type":"join","player":"X"} / {"type":"quit","player":"X"}
 *              {"type":"list","players":["A","B"]}        （回应 list-req）
 *   服务端响应：{"type":"hello-ok"} / {"type":"error","message":"..."}
 *              {"type":"pong"}
 *              {"type":"cmd","id":"n1","command":"say hi"}（allow-commands 开启时）
 *              {"type":"list-req","id":"r1"}
 *   客户端回执：{"type":"cmd-result","id":"n1","ok":true,"output":"..."}
 *
 * 安全边界：令牌鉴权；事件只进入 QQ 互通管线。
 * 下行指令执行必须显式开启 config.yml 的 bridge.allow-commands（默认关闭），
 * 输出截断到 500 字符，单次执行超时由命令执行器自身控制。
 * 背包图片 / 绑定卡等依赖 Bukkit API 的功能在非 Bukkit 端不可用（如实标注）。
 */
object BridgeServer {
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null

    class Client(
        @Volatile var socket: Socket?,
        val name: String,
    ) {
        val players = ConcurrentHashMap<String, Boolean>()
        @Volatile var lastSeen: Long = System.currentTimeMillis()
        fun send(line: String) {
            val s = socket ?: return
            try {
                s.getOutputStream().write((line + "\n").toByteArray(Charsets.UTF_8))
                s.getOutputStream().flush()
            } catch (_: Throwable) {}
        }
    }

    private val clients = ConcurrentHashMap<String, Client>()
    /** 桥客户端指令执行器（平台注入），null 或关闭时不执行任何下行命令。 */
    @Volatile private var commandRunner: ((String) -> String)? = null
    @Volatile private var allowCommands: Boolean = false
    private val nextReqId = java.util.concurrent.atomic.AtomicLong(1L)

    @Volatile var port: Int = 0
        private set

    fun start(port: Int, token: String, runner: ((String) -> String)? = null, allowCmds: Boolean = false) {
        if (running.get()) return
        if (port <= 0 || token.isBlank()) return
        commandRunner = runner
        allowCommands = allowCmds && runner != null
        this.port = port
        running.set(true)
        Thread({
            try {
                val socket = ServerSocket()
                socket.bind(InetSocketAddress(port))
                serverSocket = socket
                while (running.get()) {
                    val client = socket.accept()
                    Thread { handle(client, token) }.apply { isDaemon = true }.start()
                }
            } catch (_: Throwable) {
                if (running.get()) running.set(false)
            }
        }, "Agent-Bridge").apply { isDaemon = true }.start()
    }

    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        clients.values.forEach { runCatching { it.socket?.close() } }
        clients.clear()
        serverSocket = null
    }

    /** WebUI / 状态接口用的桥状态快照。 */
    fun snapshot(): Map<String, Any> {
        val servers = clients.values
            .sortedBy { it.name }
            .map { c ->
                mapOf(
                    "name" to c.name,
                    "players" to c.players.keys.sorted(),
                    "connected" to (c.socket?.isClosed?.not() == true),
                    "last-seen" to c.lastSeen,
                )
            }
        return mapOf(
            "port" to port,
            "running" to running.get(),
            "allow-commands" to allowCommands,
            "servers" to servers,
        )
    }

    /** 向指定桥客户端下发控制台指令（WebUI / QQ 触发）。 */
    fun sendCommand(serverNames: Collection<String>, id: String, command: String) {
        if (!running.get()) return
        for (name in serverNames) {
            clients[name]?.send(JSON.toJSONString(mapOf("type" to "cmd", "id" to id, "command" to command)))
        }
    }

    /** 向所有桥客户端请求一次在线列表（WebUI 刷新 / 定时任务可调用）。 */
    fun requestLists() {
        if (!running.get()) return
        for (c in clients.values) {
            c.send(JSON.toJSONString(mapOf("type" to "list-req", "id" to "r${nextReqId.incrementAndGet()}")))
        }
    }

    private fun handle(socket: Socket, expectedToken: String) {
        var serverName = ""
        var client: Client? = null
        try {
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
            socket.getOutputStream().write((JSON.toJSONString(mapOf("type" to "hello-ok")) + "\n").toByteArray())
            socket.getOutputStream().flush()
            while (running.get()) {
                val line = reader.readLine() ?: break
                val msg = runCatching { JSON.parseObject(line) }.getOrNull() ?: continue
                when (msg.getString("type")) {
                    "hello" -> {
                        if (msg.getString("token") != expectedToken) {
                            socket.getOutputStream().write(
                                (JSON.toJSONString(mapOf("type" to "error", "message" to "令牌无效")) + "\n").toByteArray()
                            )
                            return
                        }
                        serverName = msg.getString("server")?.trim()?.take(32).orEmpty().ifBlank { "unnamed" }
                        client = Client(socket, serverName)
                        clients[serverName] = client
                        // 新桥接入立即要一次在线列表
                        client.send(JSON.toJSONString(mapOf("type" to "list-req", "id" to "r${nextReqId.incrementAndGet()}")))
                    }
                    "chat" -> {
                        val player = msg.getString("player")?.trim().orEmpty()
                        val message = msg.getString("message").orEmpty()
                        if (player.isNotEmpty() && message.isNotEmpty() && serverName.isNotEmpty()) {
                            agent.QClient.broadcastGameMessage(player, message)
                        }
                    }
                    "join" -> {
                        val player = msg.getString("player")?.trim().orEmpty()
                        if (player.isNotEmpty() && serverName.isNotEmpty()) {
                            client?.players?.putIfAbsent(player, true)
                            agent.QClient.broadcastPlayerJoin(player)
                        }
                    }
                    "quit" -> {
                        val player = msg.getString("player")?.trim().orEmpty()
                        if (player.isNotEmpty() && serverName.isNotEmpty()) {
                            client?.players?.remove(player)
                            agent.QClient.broadcastPlayerQuit(player)
                        }
                    }
                    "list" -> {
                        client?.lastSeen = System.currentTimeMillis()
                        client?.players?.clear()
                        val players = msg.getJSONArray("players")
                        for (i in 0 until (players?.size ?: 0)) {
                            val p = players?.getString(i)?.trim().orEmpty()
                            if (p.isNotEmpty()) client?.players?.putIfAbsent(p, true)
                        }
                    }
                    "cmd-result" -> {
                        client?.lastSeen = System.currentTimeMillis()
                        runCatching {
                            agent.web.BridgeEvents.onCmdResult(
                                msg.getString("id").orEmpty(),
                                msg.getBoolean("ok") == true,
                                msg.getString("output").orEmpty().take(500),
                                serverName,
                            )
                        }
                    }
                    "cmd" -> {
                        client?.lastSeen = System.currentTimeMillis()
                        val id = msg.getString("id").orEmpty().ifBlank { "c" + nextReqId.incrementAndGet().toString() }
                        runCommand(client!!, id, msg.getString("command").orEmpty())
                    }
                    "ping" -> socket.getOutputStream().write((JSON.toJSONString(mapOf("type" to "pong")) + "\n").toByteArray())
                }
            }
        } catch (_: Throwable) {
        } finally {
            if (serverName.isNotEmpty()) clients.remove(serverName)
            runCatching { socket.close() }
        }
    }

    /** 处理一条下行指令（桥客户端发起）：鉴权 + 开关 + 执行 + 回执。 */
    private fun runCommand(client: Client, id: String, command: String) {
        if (!allowCommands) {
            client.send(JSON.toJSONString(mapOf("type" to "cmd-result", "id" to id, "ok" to false, "output" to "桥指令执行未开启（bridge.allow-commands）")))
            return
        }
        val cmd = command.trim()
        if (cmd.isEmpty() || cmd.length > 256) {
            client.send(JSON.toJSONString(mapOf("type" to "cmd-result", "id" to id, "ok" to false, "output" to "空命令或超长")))
            return
        }
        Thread({
            val runner = commandRunner
            val output = try { runner?.invoke(cmd) } catch (t: Throwable) { "执行异常: ${t.message}" }
            client.send(JSON.toJSONString(mapOf("type" to "cmd-result", "id" to id, "ok" to true, "output" to (output ?: "").take(500))))
        }, "Agent-Bridge-Cmd").apply { isDaemon = true }.start()
    }
}
