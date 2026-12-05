package agent.nukkit

import agent.config.AgentConfigReader
import agent.provider.AdminMode
import agent.provider.ChatFormat
import agent.provider.CustomCommandDetail
import agent.provider.Motd
import agent.provider.PlayerEventFormat
import agent.provider.WhiteList
import org.powernukkitx.plugin.Plugin
import org.powernukkitx.utils.Config
import java.io.File

/**
 * Nukkit / PowerNukkitX 配置管理：继承 [AgentConfigReader]，
 * 获得与 Spigot 版完全一致的配置语义（含 ai.yml 优先回退与全字段 schema）。
 */
class NukkitConfigManager(private val plugin: HuHoBotNukkit) : AgentConfigReader() {

    val configFile: File = File(plugin.dataFolder, "config.yml")
    private var props: Map<String, String> = emptyMap()

    fun initialize() { reload() }

    fun reload() {
        if (!configFile.exists()) {
            configFile.parentFile.mkdirs()
            plugin.saveResource("config.yml", false)
        }
        props = parseFlat(configFile)
        aiProps = parseFlat(File(plugin.dataFolder, "ai.yml"))
    }

    // ai.yml：独立文件，缺失时释放插件资源
    private var aiProps: Map<String, String> = emptyMap()

    private fun get(key: String, def: String): String = props[key] ?: def
    private fun getBool(key: String, def: Boolean): Boolean =
        props[key]?.lowercase()?.let { it == "true" || it == "yes" || it == "on" } ?: def
    private fun getInt(key: String, def: Int): Int = props[key]?.toIntOrNull() ?: def
    private fun getLong(key: String, def: Long): Long = props[key]?.toLongOrNull() ?: def
    private fun getDouble(key: String, def: Double): Double = props[key]?.toDoubleOrNull() ?: def
    private fun getList(key: String): List<String> =
        props[key]?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()

    /* ── AgentConfigReader 基础读取层 ── */

    override fun rawStr(path: String, def: String): String = get(path, def)
    override fun rawBool(path: String, def: Boolean): Boolean = getBool(path, def)
    override fun rawInt(path: String, def: Int): Int = getInt(path, def)
    override fun rawLong(path: String, def: Long): Long = getLong(path, def)
    override fun rawDouble(path: String, def: Double): Double = getDouble(path, def)
    override fun rawStrList(path: String): List<String> = getList(path)
    override fun rawMapList(path: String): List<Map<*, *>> = emptyList()
    override fun rawAny(path: String): Any? = props[path]
    override fun rawAnyList(path: String): List<Any> {
        val raw = props[path]?.removePrefix("[")?.removeSuffix("]") ?: return emptyList()
        return raw.split(',').map { it.trim().removeSurrounding("'").removeSurrounding("\"") }
            .filter { it.isNotEmpty() }.map { it as Any }
    }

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
    fun webUiPort(): Int = getInt("webui-port", 5678)
    fun webUiBindAddress(): String = get("webui-bind-address", "127.0.0.1")
    override fun aiHas(path: String): Boolean = aiProps.containsKey(path)
    override fun cfgWarn(msg: String) { plugin.log_warning(msg) }
    override fun cfgInfo(msg: String) { plugin.log_info(msg) }
    override fun fallbackServerPort(): Int = plugin.server.port
    override val dataDir: File get() = plugin.dataFolder.resolve("data")
    override val changedOnActivation: Set<String> get() = emptySet()

    /* ── 对外便捷读取（基础层为 protected） ── */
    internal fun chatlogKeep(): Int = rawInt("chatlog.keep", 300)
    internal fun dataDirectory(): File = dataDir

    /* ── Nukkit 专属 ── */

    override fun customCommands(): List<CustomCommandDetail> {
        val out = mutableListOf<CustomCommandDetail>()
        for (i in 0 until 64) {
            val key = rawStr("custom-commands." + i + ".key", "")
            if (key.isEmpty()) continue
            out.add(CustomCommandDetail(
                key = key,
                command = rawStr("custom-commands." + i + ".command", ""),
                permission = rawInt("custom-commands." + i + ".permission", 0),
                pushMenu = rawBool("custom-commands." + i + ".push-menu", true),
            ))
        }
        return out
    }

    companion object {
        /** 极简 YAML 解析：任意层级嵌套 + 数组；无第三方依赖。 */
        fun parseFlat(file: File): Map<String, String> {
            val out = mutableMapOf<String, String>()
            if (!file.exists()) return out
            data class Level(val indent: Int, val prefix: String)
            val stack = ArrayDeque<Level>()
            stack.addLast(Level(-1, ""))
            for (raw in file.readLines()) {
                val line = raw.substringBefore('#')
                if (line.isBlank()) continue
                val indent = line.length - line.trimStart().length
                val trimmed = line.trim()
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
