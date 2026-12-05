package agent.web

import java.util.concurrent.ConcurrentLinkedDeque

/** 桥指令回执的近期记录（WebUI 状态展示用），最多保留 20 条。 */
object BridgeEvents {
    class CmdResult(
        val id: String,
        val ok: Boolean,
        val output: String,
        val server: String,
        val at: Long = System.currentTimeMillis(),
    )

    private val recent = ConcurrentLinkedDeque<CmdResult>()

    fun onCmdResult(id: String, ok: Boolean, output: String, server: String) {
        while (recent.size >= 20) recent.pollFirst()
        recent.addLast(CmdResult(id, ok, output, server))
    }

    fun snapshot(): List<Map<String, Any>> =
        recent.toList().map { mapOf("id" to it.id, "ok" to it.ok, "output" to it.output, "server" to it.server, "at" to it.at) }
}
