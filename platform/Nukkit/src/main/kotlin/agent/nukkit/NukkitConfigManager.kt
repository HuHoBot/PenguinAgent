package agent.nukkit

import agent.provider.CustomCommandDetail
import agent.provider.AdminMode
import agent.provider.ChatFormat
import agent.provider.Motd
import agent.provider.PlayerEventFormat
import agent.provider.WhiteList
import org.powernukkitx.utils.Config
import java.io.File

/**
 * Nukkit / PowerNukkitX 配置管理。
 *
 * config.yml 与 Spigot 版同构（共用同一份全量配置模板），
 * 字段路径保持一致，便于用户跨平台迁移。
 */
class NukkitConfigManager(private val plugin: HuHoBotNukkit) {

    val configFile: File = File(plugin.dataFolder, "config.yml")
    private var cfg: Config? = null

    fun initialize() {
        reload()
    }

    fun reload() {
        if (!configFile.exists()) {
            configFile.parentFile.mkdirs()
            // 内置全量配置模板由插件资源提供
            plugin.saveResource("config.yml", false)
        }
        // Nukkit Config 构造(File, type) 时即完成读取
        cfg = Config(configFile, Config.YAML)
    }

    private fun c(): Config = cfg ?: throw IllegalStateException("config.yml 未加载")

    fun botAppId(): String = c().getString("bot.app-id", "") ?: ""
    fun botSecret(): String = c().getString("bot.secret", "") ?: ""
    fun botName(): String = c().getString("bot.name", "HuHoBot") ?: "HuHoBot"
    fun webUiPort(): Int = (c().get("webui-port") as? Number)?.toInt() ?: 5678
    fun webUiBindAddress(): String = c().getString("webui-bind-address", "127.0.0.1") ?: "127.0.0.1"

    @Suppress("UNCHECKED_CAST")
    fun groupOpenIds(): List<String> = (c().get("bot.groups") as? List<String>) ?: emptyList()

    fun chatFormat(): ChatFormat = ChatFormat(
        fromGame = c().getString("chat-format.from-game", "[游戏] {name}: {message}") ?: "[游戏] {name}: {message}",
        fromGroup = c().getString("chat-format.from-group", "[QQ] {name}: {message}") ?: "[QQ] {name}: {message}",
        postChat = c().getBoolean("chat-format.post-chat", true),
        startWith = c().getString("chat-format.start-with", "") ?: "",
        stripColourCodes = c().getBoolean("chat-format.strip-colour-codes", true)
    )

    fun playerEventFormat(): PlayerEventFormat = PlayerEventFormat(
        joinEnabled = c().getBoolean("player-events.join.enabled", true),
        joinFormat = c().getString("player-events.join.format", "[游戏] {name} 加入了服务器") ?: "[游戏] {name} 加入了服务器",
        quitEnabled = c().getBoolean("player-events.quit.enabled", true),
        quitFormat = c().getString("player-events.quit.format", "[游戏] {name} 离开了服务器") ?: "[游戏] {name} 离开了服务器",
        alwaysForward = c().getBoolean("player-events.always-forward", false),
        deathEnabled = c().getBoolean("player-events.death.enabled", true),
        deathFormat = c().getString("player-events.death.format", "[游戏] {name} {message}") ?: "[游戏] {name} {message}",
        usePluginMessage = c().getBoolean("player-events.death.use-plugin-message", false)
    )

    fun motd(): Motd = Motd(
        serverIP = c().getString("motd.server-ip", "127.0.0.1") ?: "127.0.0.1",
        serverPort = (c().get("motd.server-port") as? Number)?.toInt() ?: plugin.server.port,
        api = c().getString("motd.api", "")?.takeIf(String::isNotBlank)
            ?: "https://motd.minebbs.com/api/status?ip={ip}&stype=auto",
        text = c().getString("motd.text", "") ?: "",
        postImg = c().getBoolean("motd.post-img", true),
        useMarkdown = c().getBoolean("motd.use-markdown", true)
    )

    fun whiteList(): WhiteList = WhiteList(
        addCommand = c().getString("binding.whitelist.add-command", "whitelist add {name}") ?: "whitelist add {name}",
        delCommand = c().getString("binding.whitelist.remove-command", "whitelist remove {name}") ?: "whitelist remove {name}"
    )

    fun filterRegexList(): List<String> =
        (c().get("filter-regex") as? List<String>) ?: emptyList()

    fun adminMode(): AdminMode = AdminMode.from(c().getString("admin.mode", "both")) ?: AdminMode.BOTH

    fun adminOpenIds(): List<String> =
        (c().get("admin.openids") as? List<String>) ?: emptyList()

    fun customCommands(): List<CustomCommandDetail> {
        // 自定义命令与 Spigot 同构：custom-commands 列表（key / command / permission / push-menu）
        val list = c().get("custom-commands") as? List<Map<String, Any>> ?: return emptyList()
        return list.mapNotNull { m ->
            val key = m["key"]?.toString() ?: return@mapNotNull null
            CustomCommandDetail(
                key = key,
                command = m["command"]?.toString() ?: "",
                permission = (m["permission"] as? Number)?.toInt() ?: 0,
                pushMenu = m["push-menu"] as? Boolean ?: true,
            )
        }
    }
}
