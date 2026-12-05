package agent.allay

import agent.config.AgentConfigReader
import java.io.File

/**
 * Allay 配置管理：继承 [AgentConfigReader]，获得与 Spigot 版完全一致的
 * 配置语义（含 ai.yml 优先回退与全字段 schema）。轻量 YAML 解析，无第三方依赖。
 */
class AllayConfigManager(private val plugin: HuHoBotAllay) : AgentConfigReader() {

    val configFile: File = plugin.pluginContainer.dataFolder().resolve("config.yml").toFile()
    private var props: Map<String, String> = emptyMap()
    private var aiProps: Map<String, String> = emptyMap()

    fun initialize() { reload() }

    fun reload() {
        ensureFile(configFile)
        props = parseYaml(configFile)
        val aiFile = plugin.pluginContainer.dataFolder().resolve("ai.yml").toFile()
        ensureFile(aiFile)
        aiProps = parseYaml(aiFile)
    }

    private fun ensureFile(file: File) {
        if (!file.exists()) {
            file.parentFile.mkdirs()
            runCatching {
                plugin.javaClass.classLoader.getResourceAsStream(file.name)?.use { input ->
                    file.outputStream().use { input.copyTo(it) }
                }
            }
        }
    }

    private fun get(key: String, def: String): String = props[key] ?: def
    private fun getBool(key: String, def: Boolean): Boolean =
        props[key]?.lowercase()?.let { it == "true" || it == "yes" || it == "on" } ?: def
    private fun getInt(key: String, def: Int): Int = props[key]?.toIntOrNull() ?: def
    private fun getList(key: String): List<String> =
        props[key]?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()

    /* ── AgentConfigReader 基础读取层 ── */

    override fun rawStr(path: String, def: String): String = get(path, def)
    override fun rawBool(path: String, def: Boolean): Boolean = getBool(path, def)
    override fun rawInt(path: String, def: Int): Int = getInt(path, def)
    override fun rawLong(path: String, def: Long): Long = props[path]?.toLongOrNull() ?: def
    override fun rawDouble(path: String, def: Double): Double = props[path]?.toDoubleOrNull() ?: def
    override fun rawStrList(path: String): List<String> = getList(path)
    override fun rawMapList(path: String): List<Map<*, *>> = emptyList()
    override fun rawAny(path: String): Any? = props[path]
    override fun rawAnyList(path: String): List<Any> = getList(path).map { it as Any }
    override fun rawHas(path: String, ignoreCase: Boolean): Boolean = props.containsKey(path)
    override fun rawIsList(path: String): Boolean = props[path]?.startsWith("[") == true
    override fun rawSectionKeys(path: String): List<String> =
        props.keys.filter { it.startsWith("$path.") }.map { it.removePrefix("$path.").substringBefore('.') }.distinct()
    override fun rawSectionValues(path: String): Map<String, Any?> =
        props.filterKeys { it.startsWith("$path.") }.mapKeys { it.key.removePrefix("$path.") }
    override fun aiStr(path: String, def: String): String = aiProps[path] ?: def
    override fun aiBool(path: String, def: Boolean): Boolean =
        aiProps[path]?.lowercase()?.let { it == "true" } ?: def
    override fun aiInt(path: String, def: Int): Int = aiProps[path]?.toIntOrNull() ?: def
    override fun aiStrList(path: String): List<String> =
        aiProps[path]?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
    override fun aiSectionKeys(path: String): List<String> =
        aiProps.keys.filter { it.startsWith("$path.") }.map { it.removePrefix("$path.").substringBefore('.') }.distinct()
    override fun aiSectionValues(path: String): Map<String, Any?> =
        aiProps.filterKeys { it.startsWith("$path.") }.mapKeys { it.key.removePrefix("$path.") }
    override fun aiHas(path: String): Boolean = aiProps.containsKey(path)
    override fun cfgWarn(msg: String) { plugin.log_warning(msg) }
    override fun cfgInfo(msg: String) { plugin.log_info(msg) }
    override fun fallbackServerPort(): Int = 19132
    /* ── 对外便捷读取（基础层为 protected） ── */
    fun dataDirectory(): File = dataDir
    fun chatlogKeep(): Int = rawInt("chatlog.keep", 300)
    fun webUiPort(): Int = rawInt("webui-port", 5678)
    fun webUiBindAddress(): String = rawStr("webui-bind-address", "127.0.0.1")

    override val dataDir: File get() = plugin.pluginContainer.dataFolder().resolve("data").toFile()
    override val changedOnActivation: Set<String> get() = emptySet()

    companion object {
        /** 极简 YAML 解析：任意层级嵌套 + 数组；无第三方依赖。 */
        fun parseYaml(file: File): Map<String, String> {
            val out = mutableMapOf<String, String>()
            if (!file.exists()) return out
            data class Level(val indent: Int, val prefix: String)
            val stack = ArrayDeque<Level>()
            stack.addLast(Level(-1, ""))
            for (raw in file.readLines()) {
                val noComment = raw.substringBefore('#')
                if (noComment.isBlank()) continue
                val indent = noComment.length - noComment.trimStart().length
                val trimmed = noComment.trim()
                if (trimmed.startsWith("- ")) continue
                val idx = trimmed.indexOf(':')
                if (idx <= 0) continue
                while (stack.size > 1 && stack.last().indent >= indent) stack.removeLast()
                val parentPrefix = stack.last().prefix
                val key = trimmed.substring(0, idx).trim()
                var value = trimmed.substring(idx + 1).trim()
                if (value.isEmpty()) {
                    stack.addLast(Level(indent, parentPrefix + key + "."))
                    continue
                }
                if (value.length >= 2 && ((value.startsWith("'") && value.endsWith("'")) || (value.startsWith("\"") && value.endsWith("\"")))) {
                    value = value.substring(1, value.length - 1)
                }
                out[parentPrefix + key] = value
            }
            return out
        }
    }
}
