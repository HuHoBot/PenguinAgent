package agent.ai

import com.alibaba.fastjson.JSONArray
import com.alibaba.fastjson.JSONObject
import java.io.File

/**
 * 蜘蛛网记忆库的 Agent 工具面：AI 可搜索、读取（含邻居）、写入、建立连接。
 * 库文件位于 <data>/agent-memory-graph/<bank>.json；bank 名只允许安全字符，防目录穿越。
 */
object MemoryTools {
    const val TOOL_MEMORY_SEARCH = "memory_search"
    const val TOOL_MEMORY_READ = "memory_read"
    const val TOOL_MEMORY_WRITE = "memory_write"
    const val TOOL_MEMORY_LINK = "memory_link"

    val NAMES = setOf(TOOL_MEMORY_SEARCH, TOOL_MEMORY_READ, TOOL_MEMORY_WRITE, TOOL_MEMORY_LINK)

    fun graph(plugin: agent.HuHoBot, bank: String): MemoryGraph {
        val clean = bank.trim().ifEmpty { "default" }
        require(Regex("[A-Za-z0-9_-]{1,32}").matches(clean)) { "记忆库名称只允许字母、数字、下划线与连字符" }
        val base = plugin.getDataDirectory()?.resolve("agent-memory-graph") ?: File("agent-memory-graph")
        return MemoryGraph(File(base, "$clean.json"))
    }

    fun definitions(): JSONArray = JSONArray().apply {
        add(typed(TOOL_MEMORY_SEARCH, "按关键词搜索蜘蛛网记忆库，返回最相关的记忆（标题/正文/标签/编号）。", mapOf(
            "query" to JSONObject().apply { put("type", "string"); put("maxLength", 500) },
            "limit" to JSONObject().apply { put("type", "integer"); put("minimum", 1); put("maximum", 20) }
        ), listOf("query")))
        add(typed(TOOL_MEMORY_READ, "读取一条记忆及其一跳邻居（沿连接的蜘蛛网结构）。", mapOf(
            "id" to JSONObject().apply { put("type", "string"); put("maxLength", 32) }
        ), listOf("id")))
        add(typed(TOOL_MEMORY_WRITE, "新建或更新记忆。提供 id 时更新该记忆；否则新建。可同时用 links 指定 [[目标id, 关系名]]。", mapOf(
            "id" to JSONObject().apply { put("type", "string"); put("maxLength", 32) },
            "title" to JSONObject().apply { put("type", "string"); put("maxLength", 100) },
            "body" to JSONObject().apply { put("type", "string"); put("maxLength", 4000) },
            "tags" to JSONObject().apply { put("type", "array"); put("items", JSONObject().apply { put("type", "string"); put("maxLength", 32) }) },
            "links" to JSONObject().apply { put("type", "array"); put("items", JSONObject().apply { put("type", "array") }) }
        ), listOf("title", "body")))
        add(typed(TOOL_MEMORY_LINK, "在两条记忆之间建立有向连接并命名关系（蜘蛛网织网）。", mapOf(
            "from" to JSONObject().apply { put("type", "string"); put("maxLength", 32) },
            "to" to JSONObject().apply { put("type", "string"); put("maxLength", 32) },
            "label" to JSONObject().apply { put("type", "string"); put("maxLength", 64) }
        ), listOf("from", "to", "label")))
    }

    private fun typed(name: String, description: String, properties: Map<String, JSONObject>, required: List<String>): JSONObject =
        JSONObject().apply {
            put("type", "function")
            put("function", JSONObject().apply {
                put("name", name); put("description", description)
                put("parameters", JSONObject().apply {
                    put("type", "object"); put("properties", JSONObject().apply { properties.forEach { (k, v) -> put(k, v) } })
                    put("required", JSONArray(required))
                })
            })
        }

    /** 执行记忆工具；任何失败都返回可读错误文本而不是抛出（不中断 agent 循环）。 */
    fun execute(plugin: agent.HuHoBot, bank: String, name: String, args: JSONObject): AgentTools.ToolResult = try {
        val g = graph(plugin, bank)
        when (name) {
            TOOL_MEMORY_SEARCH -> {
                val query = args.getString("query").orEmpty()
                val limit = (args.getIntValue("limit").takeIf { it > 0 } ?: 5).coerceAtMost(20)
                val nodes = g.relevant(query, limit)
                AgentTools.ToolResult(if (nodes.isEmpty()) "没有找到相关记忆。" else
                    nodes.joinToString("\n") { n -> "[${n.id}] ${n.title}（标签：${n.tags.joinToString("、").ifEmpty { "无" }}）：${n.body.take(300)}" })
            }
            TOOL_MEMORY_READ -> {
                val (center, neighbors) = g.neighbors(args.getString("id").orEmpty())
                if (center == null) AgentTools.ToolResult("记忆不存在。")
                else AgentTools.ToolResult(buildString {
                    append("[${center.id}] ${center.title}：${center.body}")
                    if (neighbors.isNotEmpty()) {
                        append("\n相关记忆：")
                        for ((from, label, to) in neighbors.take(20)) append("\n- ${to.id} ${to.title}（${label}）")
                    }
                })
            }
            TOOL_MEMORY_WRITE -> {
                val id = args.getString("id")?.trim().orEmpty()
                val title = args.getString("title")?.trim().orEmpty()
                val body = args.getString("body")?.trim().orEmpty()
                require(title.length in 1..100 && body.length in 1..4000) { "标题需 1-100 字，正文需 1-4000 字" }
                val tags = args.getJSONArray("tags")?.map { it.toString() } ?: emptyList()
                val node = if (id.isNotEmpty()) g.update(id, body = body, title = title, tags = tags)
                    ?: return AgentTools.ToolResult("要更新的记忆 $id 不存在。")
                else {
                    val links = args.getJSONArray("links")?.mapNotNull { row ->
                        (row as? JSONArray)?.takeIf { it.size == 2 }?.let { (it[0].toString() to it[1].toString()) }
                    } ?: emptyList()
                    g.create(title, body, tags, links)
                }
                AgentTools.ToolResult("已保存记忆 ${node.id}：${node.title}")
            }
            TOOL_MEMORY_LINK -> {
                val ok = g.connect(args.getString("from").orEmpty(), args.getString("to").orEmpty(), args.getString("label").orEmpty().ifEmpty { "关联" })
                AgentTools.ToolResult(if (ok) "连接已建立。" else "连接失败：检查两条记忆是否存在。")
            }
            else -> AgentTools.ToolResult("未知记忆操作。")
        }
    } catch (error: Exception) {
        AgentTools.ToolResult("记忆操作失败：${error.message}")
    }
}
