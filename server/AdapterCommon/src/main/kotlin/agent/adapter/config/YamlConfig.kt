package agent.adapter.config

import agent.provider.AdminMode
import agent.provider.ChatFormat
import agent.provider.CustomCommandDetail
import agent.provider.Motd
import agent.provider.PlayerEventFormat
import agent.provider.WhiteList
import java.io.File
import java.io.InputStream

/**
 * Allay、Nukkit 与代理端共享的轻量 YAML 配置读取器。
 *
 * 保留 Kotlin 构造器、命名参数和 getter API；配置读写及解析由 Java 核心负责。
 */
class YamlConfig(
    val file: File,
    private val defaultPort: Int,
    private val logger: (String) -> Unit
) {
    private val core = YamlConfigCore(file, defaultPort) { message -> logger(message) }

    fun initialize(defaultConfig: () -> InputStream?) {
        core.initialize { defaultConfig() }
    }

    @Synchronized
    fun reload() {
        core.reload()
    }

    fun botAppId(): String = core.botAppId()
    fun botSecret(): String = core.botSecret()
    fun botName(): String = core.botName()
    fun serverName(): String = core.serverName()
    fun groupOpenIds(): List<String> = core.groupOpenIds()
    fun suppressQqBotConsoleOutput(): Boolean = core.suppressQqBotConsoleOutput()

    fun redisEnabled(): Boolean = core.redisEnabled()
    fun redisHost(): String = core.redisHost()
    fun redisPort(): Int = core.redisPort()
    fun redisPassword(): String? = core.redisPassword()
    fun redisChannel(): String = core.redisChannel()

    fun chatFormat(): ChatFormat = core.chatFormat()
    fun playerEventFormat(): PlayerEventFormat = core.playerEventFormat()
    fun markdownFiles(): Map<String, String> = core.markdownFiles()
    fun motd(): Motd = core.motd()
    fun whiteList(): WhiteList = core.whiteList()

    fun filterRegexList(): List<String> = core.filterRegexList()
    fun adminMode(): AdminMode = core.adminMode()
    fun adminOpenIds(): List<String> = core.adminOpenIds()
    fun fullForwardingByDefault(): Boolean = core.fullForwardingByDefault()
    fun commandSwitches(): Map<String, Boolean> = core.commandSwitches()

    fun auditBaseUrl(): String? = core.auditBaseUrl()
    fun auditApiKey(): String? = core.auditApiKey()
    fun auditModel(): String? = core.auditModel()
    fun customCommands(): List<CustomCommandDetail> = core.customCommands()
}
