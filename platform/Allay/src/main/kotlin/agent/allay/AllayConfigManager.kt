package agent.allay

import agent.provider.AdminMode
import agent.provider.ChatFormat
import agent.provider.CustomCommandDetail
import agent.provider.Motd
import agent.provider.PlayerEventFormat
import agent.provider.WhiteList
import java.io.File

/**
 * Allay 配置管理：config.yml 与 Spigot 版同构（共用同一份全量模板）。
 * 内置两级 key + 简单数组的轻量解析，避免引入额外 YAML 依赖。
 */
class AllayConfigManager(private val plugin: HuHoBotAllay) {

    val configFile: File = plugin.pluginContainer.dataFolder().resolve("config.yml").toFile()
    private var props: Map<String, String> = emptyMap()

    fun initialize() { reload() }

    fun reload() {
        if (!configFile.exists()) {
            configFile.parentFile.mkdirs()
            // 从插件 jar 资源释放全量配置模板
            runCatching {
                plugin.javaClass.classLoader.getResourceAsStream("config.yml")?.use { input ->
                    configFile.outputStream().use { input.copyTo(it) }
                }
            }
        }
        props = parseYaml(configFile)
    }

    private fun get(key: String, def: String): String = props[key] ?: def
    private fun getBoolean(key: String, def: Boolean): Boolean =
        props[key]?.lowercase()?.let { it == "true" || it == "yes" || it == "on" } ?: def
    private fun getInt(key: String, def: Int): Int = props[key]?.toIntOrNull() ?: def
    private fun getList(key: String): List<String> =
        props[key]?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()

    fun botAppId(): String = get("bot.app-id", "")
    fun botSecret(): String = get("bot.secret", "")
    fun botName(): String = get("bot.name", "HuHoBot")
    fun webUiPort(): Int = getInt("webui-port", 5678)
    fun webUiBindAddress(): String = get("webui-bind-address", "127.0.0.1")
    fun groupOpenIds(): List<String> = getList("bot.groups")

    fun chatFormat(): ChatFormat = ChatFormat(
        fromGame = get("chat-format.from-game", "[游戏] {name}: {message}"),
        fromGroup = get("chat-format.from-group", "[QQ] {name}: {message}"),
        postChat = getBoolean("chat-format.post-chat", true),
        startWith = get("chat-format.start-with", ""),
        stripColourCodes = getBoolean("chat-format.strip-colour-codes", true)
    )

    fun playerEventFormat(): PlayerEventFormat = PlayerEventFormat(
        joinEnabled = getBoolean("player-events.join.enabled", true),
        joinFormat = get("player-events.join.format", "[游戏] {name} 加入了服务器"),
        quitEnabled = getBoolean("player-events.quit.enabled", true),
        quitFormat = get("player-events.quit.format", "[游戏] {name} 离开了服务器"),
        alwaysForward = getBoolean("player-events.always-forward", false),
        deathEnabled = getBoolean("player-events.death.enabled", true),
        deathFormat = get("player-events.death.format", "[游戏] {name} {message}"),
        usePluginMessage = getBoolean("player-events.death.use-plugin-message", false)
    )

    fun motd(): Motd = Motd(
        serverIP = get("motd.server-ip", "127.0.0.1"),
        serverPort = getInt("motd.server-port", 19132),
        api = get("motd.api", "https://motd.minebbs.com/api/status?ip={ip}&stype=auto"),
        text = get("motd.text", ""),
        postImg = getBoolean("motd.post-img", true),
        useMarkdown = getBoolean("motd.use-markdown", true)
    )

    fun whiteList(): WhiteList = WhiteList(
        addCommand = get("binding.whitelist.add-command", "whitelist add {name}"),
        delCommand = get("binding.whitelist.remove-command", "whitelist remove {name}")
    )

    fun filterRegexList(): List<String> = getList("filter-regex")

    fun adminMode(): AdminMode = AdminMode.from(get("admin.mode", "both")) ?: AdminMode.BOTH

    fun adminOpenIds(): List<String> = getList("admin.openids")

    fun customCommands(): List<CustomCommandDetail> = emptyList()

    companion object {
        /** 极简 YAML 解析：任意层级嵌套 + [a, b] 数组；无第三方依赖。 */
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
