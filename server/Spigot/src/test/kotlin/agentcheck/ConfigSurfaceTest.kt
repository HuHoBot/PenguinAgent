package agentcheck

import agent.web.WebUiSchema
import com.alibaba.fastjson.JSON
import org.bukkit.configuration.file.YamlConfiguration
import kotlin.test.*

/** Guards the gap the owner keeps hitting: a WebUI field or guide that does not exist in the jar. */
class ConfigSurfaceTest {
    private val config = YamlConfiguration().apply {
        loadFromString(javaClass.getResourceAsStream("/config.yml")!!.bufferedReader().use { it.readText() })
    }

    @Test fun everyEditableWebUiPathExistsInTheShippedConfig() {
        // custom-commands ships as null (an empty opt-in), which Bukkit contains() reports as absent.
        // object-list 的子字段只是对象内部键，不是 config.yml 的顶层路径
        val virtual = setOf(
            "command", "key", "permission", "pushMenu", "custom-commands",
            "type", "url", "root", "name", "mode", "openids", "reject-reason"
        )
        val paths = mutableListOf<String>()
        fun walk(fields: com.alibaba.fastjson.JSONArray?) {
            if (fields == null) return
            for (i in 0 until fields.size) {
                val field = fields.getJSONObject(i)
                paths.add(field.getString("path"))
                walk(field.getJSONArray("fields"))
            }
        }
        val parsed = JSON.parse(WebUiSchema.toJson())
        val sections = when (parsed) {
            is com.alibaba.fastjson.JSONArray -> parsed
            is com.alibaba.fastjson.JSONObject -> parsed.getJSONArray("sections") ?: parsed.getJSONArray("SECTIONS")
            else -> null
        }
        assertNotNull(sections, "WebUI schema must be an array of sections")
        for (i in 0 until sections.size) walk(sections.getJSONObject(i).getJSONArray("fields"))
        val missing = paths.filterNot { it in virtual || config.contains(it, true) }
        assertTrue(missing.isEmpty(), "WebUI exposes paths missing from config.yml: $missing")
    }

    @Test fun everyConfigLeafIsExposedInWebUi() {
        // 这三个是 Map<String,*>，WebUI 现有控件无法安全编辑（读取方要求 ConfigurationSection），
        // config-version 是内部结构版本；commands.* 由 command-map 控件整体覆盖。
        val manual = setOf("command-aliases.map", "command-aliases.rename", "config-version", "bridge.port", "bridge.token")

        val raw = javaClass.getResourceAsStream("/config.yml")!!.bufferedReader().use { it.readText() }
        val stack = mutableListOf<Pair<Int, String>>()
        val allPaths = mutableSetOf<String>()
        for (line in raw.lines()) {
            if (line.trimStart().startsWith("#")) continue
            val match = Regex("^(\\s*)([A-Za-z][A-Za-z0-9_-]*)\\s*:").find(line) ?: continue
            val indent = match.groupValues[1].length
            val key = match.groupValues[2]
            while (stack.isNotEmpty() && stack.last().first >= indent) stack.removeAt(stack.lastIndex)
            val parent = stack.joinToString(".") { it.second }
            allPaths += if (parent.isEmpty()) key else "$parent.$key"
            stack += indent to key
        }
        val leaves = allPaths.filter { path -> allPaths.none { it != path && it.startsWith("$path.") } }

        val parsed = JSON.parse(WebUiSchema.toJson())
        val sections = when (parsed) {
            is com.alibaba.fastjson.JSONArray -> parsed
            is com.alibaba.fastjson.JSONObject -> parsed.getJSONArray("sections") ?: parsed.getJSONArray("SECTIONS")
            else -> null
        }
        assertNotNull(sections)
        val fieldPaths = mutableSetOf<String>()
        for (i in 0 until sections.size) {
            val fields = sections.getJSONObject(i).getJSONArray("fields") ?: continue
            for (j in 0 until fields.size) fieldPaths += fields.getJSONObject(j).getString("path")
        }
        val missing = leaves.filterNot { path ->
            path in manual || path.startsWith("commands.") ||
                fieldPaths.any { field -> path == field || path.startsWith("$field.") }
        }
        assertTrue(missing.isEmpty(), "config.yml has fields not editable in WebUI: $missing")
    }

    @Test fun newRuntimeSettingsAndGuidesAreActuallyShipped() {
        for (path in listOf(
            "compatibility.server-mode", "chat-log.enabled", "chat-log.page-size", "chat-log.max-length",
            "chat-log.keep", "chat-log.cooldown-seconds", "online-list.skin.offline-default-skins",
            "message.passive-reply.enhanced-groups"
        )) assertTrue(config.contains(path, true), "missing default: $path")
        // AI 配置已整体迁入 ai.yml：config.yml 不再包含这些段，ai.yml 资源必须带默认值
        val aiYml = org.bukkit.configuration.file.YamlConfiguration()
            .apply { loadFromString(javaClass.getResourceAsStream("/ai.yml")!!.bufferedReader().use { it.readText() }) }
        for (path in listOf("agent.max-steps", "agent.max-wait-seconds", "agent.max-tokens",
            "agent.timeout-seconds", "agent.system-prompt", "agent.tools",
            "chat-ai.model", "tts.format", "search.provider", "audit.model"))
            assertTrue(aiYml.contains(path, true), "missing default in ai.yml: $path")
        assertEquals(15, aiYml.getInt("agent.max-steps"))
        assertEquals(300, aiYml.getInt("agent.max-wait-seconds"))
        for (path in listOf("agent.max-steps", "agent.base-url", "chat-ai.model", "tts.base-url", "search.provider", "audit.model"))
            assertFalse(config.contains(path, true), "config.yml 不应再包含 AI 配置: $path")
        assertTrue(config.getBoolean("online-list.skin.offline-default-skins"))
        assertEquals("auto", config.getString("compatibility.server-mode"))
        for (resource in listOf("/Q&A.md", "/Q&A.txt", "/guide/README.txt", "/guide/permission-groups.example.yml",
            "/guide/timed-tasks.example.yml", "/guide/metadata.example.yaml", "/guide/addons-README.txt",
            "/guide/addons-js.example", "/guide/addons-lua.example", "/guide/addons-java.example"))
            assertNotNull(javaClass.getResourceAsStream(resource), "missing resource $resource")
    }
}
