package agent.spigot.manager

import agent.text.McTextParser


import agent.spigot.onlinelist.SkinSources

import agent.ai.AgentCommandMode
import agent.ai.AgentPrompts
import agent.provider.AdminMode
import agent.provider.ChatFormat
import agent.provider.CustomCommandDetail
import agent.provider.Motd
import agent.provider.PlayerEventFormat
import agent.provider.WhiteList
import agent.spigot.HuHoBotSpigot
import java.io.File
import kotlin.collections.get

/** Spigot 配置的初始化、升级和强类型读取入口。 */
class ConfigManager(
    private val plugin: HuHoBotSpigot
) {
    val configFile: File
        get() = File(plugin.dataFolder, "config.yml")

    @Volatile private var active: org.bukkit.configuration.file.YamlConfiguration? = null
    @Volatile private var prepared: org.bukkit.configuration.file.YamlConfiguration? = null
    @Volatile private var savedValues: Map<String, String?> = emptyMap()
    @Volatile private var changedOnActivation: Set<String> = emptySet()
    private val defaultText: String by lazy {
        plugin.getResource("config.yml")?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            ?: throw IllegalStateException("JAR 内缺少 config.yml 默认配置")
    }

    fun currentConfig(): org.bukkit.configuration.file.YamlConfiguration? = active

    fun initialize() {
        plugin.saveDefaultConfig()
        check(prepareReloadFile()) { "config.yml 无效；已保留原文件，请修复 YAML 后重新启用插件" }
        activateReload()
        reloadAiConfig()
    }

    // ── 独立 AI 配置（ai.yml）：密钥池 / 降级模型 / 备用 API / 黑白名单 ──
    // 文件缺失时从 JAR 内释放；解析失败降级为空配置（全部跟随 config.yml），不影响启动。

    val aiConfigFile: File
        get() = File(plugin.dataFolder, "ai.yml")

    @Volatile private var aiConfig: org.bukkit.configuration.file.YamlConfiguration =
        org.bukkit.configuration.file.YamlConfiguration()

    /** config.yml 中属于 AI 的顶级段：升级时整体迁入 ai.yml 并从主配置删除。 */
    private val aiSections = listOf("agent", "chat-ai", "tts", "search", "audit")

    fun reloadAiConfig() {
        try {
            if (!aiConfigFile.isFile) plugin.saveResource("ai.yml", false)
            val loaded = org.bukkit.configuration.file.YamlConfiguration()
            loaded.load(aiConfigFile)
            aiConfig = loaded
            migrateLegacyAiConfig()
        } catch (error: Exception) {
            aiConfig = org.bukkit.configuration.file.YamlConfiguration()
            plugin.logger.severe("ai.yml 解析失败，AI 增强配置（密钥池/降级/黑白名单）暂不生效：${error.message}")
        }
    }

    /**
     * 一次性迁移：把 config.yml 里的 agent/chat-ai/tts/search/audit 段搬到 ai.yml
     * （只搬 ai.yml 尚未设置的键，保留用户在 ai.yml 已填的密钥），随后从主配置删除这些段。
     */
    private fun migrateLegacyAiConfig() {
        val moved = mutableListOf<String>()
        for (section in aiSections) {
            val legacy = plugin.config.getConfigurationSection(section) ?: continue
            for (key in legacy.getKeys(true)) {
                if (legacy.isConfigurationSection(key)) continue
                val path = "$section.$key"
                if (aiConfig.contains(path)) continue // ai.yml 已配置的键不覆盖
                aiConfig.set(path, legacy.get(key))
                moved.add(path)
            }
        }
        if (moved.isEmpty()) return
        // 写 ai.yml（原子 + 备份）
        val aiBackup = File(aiConfigFile.parentFile, "data/backups").apply { mkdirs() }
        val aiTmp = File(aiConfigFile.parentFile, "ai.yml.tmp")
        aiTmp.writeText(aiConfig.saveToString())
        java.nio.file.Files.move(aiTmp.toPath(), aiConfigFile.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        aiConfig = org.bukkit.configuration.file.YamlConfiguration().apply { load(aiConfigFile) }
        // 从 config.yml 删除 AI 段（按行切顶级段，保留其余注释与键）
        val lines = configFile.readText(Charsets.UTF_8).split("\n")
        val keep = mutableListOf<String>()
        var skipping: String? = null
        for (line in lines) {
            val current = Regex("^([A-Za-z0-9_-]+):").find(line)?.groupValues?.get(1)
            if (current != null) skipping = if (current in aiSections) current else null
            if (skipping == null) keep.add(line)
        }
        val cleaned = keep.joinToString("\n")
        val cfgBackup = File(configFile.parentFile, "data/backups").apply { mkdirs() }
        val bak = java.nio.file.Files.createTempFile(cfgBackup.toPath(), "config-", ".yml")
        java.nio.file.Files.write(bak, configFile.readText(Charsets.UTF_8).toByteArray())
        val tmp = File(configFile.parentFile, "config.yml.tmp")
        tmp.writeText(cleaned)
        java.nio.file.Files.move(tmp.toPath(), configFile.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        if (prepareReloadFile()) activateReload()
        plugin.logger.info("AI 配置迁移完成：${moved.size} 项已从 config.yml 移入 ai.yml（原值备份在 data/backups）")
    }


    // ── AI 配置统一读取：ai.yml 优先，config.yml 兼容回退（迁移后 config 不再有这些键）──
    private fun aiGetString(path: String, def: String = ""): String =
        if (aiConfig.contains(path)) aiConfig.getString(path, def) ?: def
        else plugin.config.getString(path, def) ?: def
    private fun aiGetBoolean(path: String, def: Boolean = false): Boolean =
        if (aiConfig.contains(path)) aiConfig.getBoolean(path, def) else plugin.config.getBoolean(path, def)
    private fun aiGetInt(path: String, def: Int = 0): Int =
        if (aiConfig.contains(path)) aiConfig.getInt(path, def) else plugin.config.getInt(path, def)
    private fun aiGetStringList(path: String): List<String> =
        if (aiConfig.contains(path)) aiConfig.getStringList(path) else plugin.config.getStringList(path)
    private fun aiGetMapList(path: String): List<Map<*, *>> =
        if (aiConfig.contains(path)) aiConfig.getMapList(path) else plugin.config.getMapList(path)
    private fun aiGetSection(path: String): org.bukkit.configuration.ConfigurationSection? =
        if (aiConfig.contains(path)) aiConfig.getConfigurationSection(path) else plugin.config.getConfigurationSection(path)

    private fun aiList(path: String): List<String> =
        aiConfig.getStringList(path).map { it.trim() }.filter { it.isNotEmpty() }

    private fun aiString(path: String): String = aiConfig.getString(path, "")?.trim().orEmpty()

    fun aiAgentKeys(): List<String> = aiList("agent.keys")
    fun aiAgentFallbackModels(): List<String> = aiList("agent.fallback-models")
    fun aiAgentBackupBaseUrl(): String? = aiString("agent.backup-api.base-url").takeIf { it.isNotEmpty() }
    fun aiAgentBackupKeys(): List<String> = aiList("agent.backup-api.keys")
    fun aiAgentBackupModel(): String? = aiString("agent.backup-api.model").takeIf { it.isNotEmpty() }
    fun aiAgentWhitelist(): List<String> = aiList("agent.whitelist")
    fun aiAgentBlacklist(): List<String> = aiList("agent.blacklist")

    fun aiAgentMemoryGraphEnabled(): Boolean = aiConfig.getBoolean("agent.memory-graph.enabled", false)
    fun aiAgentMemoryBank(): String = aiString("agent.memory-graph.bank").ifEmpty { "default" }
    fun aiAgentMemoryGraphInject(): Int = aiConfig.getInt("agent.memory-graph.inject", 0)

    // ── 跨服务端桥（bridge）──
    fun bridgePort(): Int = plugin.config.getInt("bridge.port", 0)
    fun bridgeToken(): String = plugin.config.getString("bridge.token", "")?.trim().orEmpty()
    fun bridgeAllowCommands(): Boolean = plugin.config.getBoolean("bridge.allow-commands", false)

    /** ai.yml params 原始字符串；null = 未配置。 */
    fun aiParam(path: String): String? = aiGetString(path).takeIf { it.isNotBlank() && it != "null" }

    // ── ai.yml media 节：OCR / ASR / 图像生成 ──
    fun aiOcrBaseUrl(): String? = aiString("media.ocr.base-url").takeIf { it.isNotEmpty() }
    fun aiOcrApiKey(): String? = aiString("media.ocr.api-key").takeIf { it.isNotEmpty() }
    fun aiOcrModel(): String? = aiString("media.ocr.model").takeIf { it.isNotEmpty() }
    fun aiAsrBaseUrl(): String? = aiString("media.asr.base-url").takeIf { it.isNotEmpty() }
    fun aiAsrApiKey(): String? = aiString("media.asr.api-key").takeIf { it.isNotEmpty() }
    fun aiAsrModel(): String? = aiString("media.asr.model").takeIf { it.isNotEmpty() }
    fun aiImageGenBaseUrl(): String? = aiString("media.image-gen.base-url").takeIf { it.isNotEmpty() }
    fun aiImageGenApiKey(): String? = aiString("media.image-gen.api-key").takeIf { it.isNotEmpty() }
    fun aiImageGenModel(): String? = aiString("media.image-gen.model").takeIf { it.isNotEmpty() }

    fun aiChatKeys(): List<String> = aiList("chat-ai.keys")
    fun aiChatFallbackModels(): List<String> = aiList("chat-ai.fallback-models")
    fun aiChatBackupBaseUrl(): String? = aiString("chat-ai.backup-api.base-url").takeIf { it.isNotEmpty() }
    fun aiChatBackupKeys(): List<String> = aiList("chat-ai.backup-api.keys")
    fun aiChatBackupModel(): String? = aiString("chat-ai.backup-api.model").takeIf { it.isNotEmpty() }
    fun aiChatWhitelist(): List<String> = aiList("chat-ai.whitelist")
    fun aiChatBlacklist(): List<String> = aiList("chat-ai.blacklist")

    /** 聊天 AI 上下文条数：0 = 跟随 config.yml。 */
    fun aiChatMaxContext(): Int = aiConfig.getInt("chat-ai.max-context", 0)
    /** 非空时覆盖 config.yml 的聊天 AI 系统提示词。 */
    fun aiChatSystemPrompt(): String = aiString("chat-ai.system-prompt")
    /** 非空时覆盖 config.yml 的 Agent 系统提示词。 */
    fun aiAgentSystemPrompt(): String = aiString("agent.system-prompt")

    /** Parsing and disk work happen on the IO worker; publication is just a reference swap. */
    fun prepareReloadFile(): Boolean = try {
        if (!configFile.isFile) plugin.saveDefaultConfig()
        ConfigUpgrade.apply(configFile, defaultText)
        val loaded = org.bukkit.configuration.file.YamlConfiguration()
        loaded.loadFromString(configFile.readText(Charsets.UTF_8))
        loaded.setDefaults(org.bukkit.configuration.file.YamlConfiguration().apply { loadFromString(defaultText) })
        prepared = loaded
        true
    } catch (error: Exception) {
        prepared = null
        plugin.logger.severe("配置文件无效或无法安全升级；原文件未被覆盖，继续使用当前已加载配置：${error.message}")
        false
    }

    fun activateReload() {
        val next = prepared ?: return
        prepared = null
        val nextValues = encodeValues(next)
        val previousValues = savedValues
        changedOnActivation = if (active == null) nextValues.keys else
            (previousValues.keys + nextValues.keys).filter { previousValues[it] != nextValues[it] }.toSet()
        savedValues = nextValues
        active = next
    }

    /** Paths changed by the most recent activation; used to avoid rebuilding unrelated subsystems. */
    fun changedOnLastActivation(): Set<String> = changedOnActivation

    fun updateFile(changes: Map<String, Any?>) = ConfigUpgrade.update(configFile, defaultText, changes)

    fun pendingChanges(): Map<String, Any?> {
        val current = active ?: return emptyMap()
        return current.getValues(true).filter { (path, value) ->
            value !is org.bukkit.configuration.ConfigurationSection &&
                com.alibaba.fastjson.JSON.toJSONString(value) != savedValues[path]
        }
    }

    private fun encodeValues(config: org.bukkit.configuration.file.YamlConfiguration): Map<String, String?> =
        config.getValues(true).filterValues { it !is org.bukkit.configuration.ConfigurationSection }
            .mapValues { com.alibaba.fastjson.JSON.toJSONString(it.value) }

    fun reload() {
        if (prepareReloadFile()) activateReload()
        reloadAiConfig()
    }

    fun botAppId(): String = plugin.config.getString("bot.app-id").orEmpty()
    fun botSecret(): String = plugin.config.getString("bot.secret").orEmpty()
    fun botName(): String = plugin.config.getString("bot.name", "HuHoBot") ?: "HuHoBot"
    /** 返回服主配置的原始名称；图片渲染器解析颜色，游戏提示在发送前转成 § 码。 */
    fun serverName(): String = plugin.config.getString("serverName")?.takeIf(String::isNotBlank) ?: botName()
    fun groupOpenIds(): List<String> = plugin.config.getStringList("bot.groups")

    /** 群连续多次发送失败（已解散/机器人被移出）后自动移出 bot.groups，并保留配置备份。 */
    fun removeGroupOpenId(openId: String): Boolean {
        val current = plugin.config.getStringList("bot.groups")
        val next = current.filter { it != openId }
        if (next.size == current.size) return false
        updateFile(mapOf("bot.groups" to next))
        reload()
        return true
    }
    fun suppressQqBotConsoleOutput(): Boolean =
        plugin.config.getBoolean("bot.suppress-console-output", true)

    fun commandSender(): String = plugin.config.getString("command-sender", "Hybrid")!!

    fun chatFormat(): ChatFormat = ChatFormat(
        fromGame = plugin.config.getString("chat-format.from-game", "[游戏] {name}: {message}")!!,
        fromGroup = plugin.config.getString("chat-format.from-group", "[QQ] {name}: {message}")!!,
        postChat = plugin.config.getBoolean("chat-format.post-chat", true),
        startWith = plugin.config.getString("chat-format.start-with", "")!!,
        stripColourCodes = plugin.config.getBoolean("chat-format.strip-colour-codes", true)
    )

    fun playerEventFormat(): PlayerEventFormat = PlayerEventFormat(
        joinEnabled = plugin.config.getBoolean("player-events.join.enabled", true),
        joinFormat = plugin.config.getString(
            "player-events.join.format",
            "[游戏] {name} 加入了服务器"
        )!!,
        quitEnabled = plugin.config.getBoolean("player-events.quit.enabled", true),
        quitFormat = plugin.config.getString(
            "player-events.quit.format",
            "[游戏] {name} 离开了服务器"
        )!!,
        alwaysForward = plugin.config.getBoolean("player-events.always-forward", false),
        deathEnabled = plugin.config.getBoolean("player-events.death.enabled", true),
        deathFormat = plugin.config.getString(
            "player-events.death.format",
            "[游戏] {message}"
        )!!
    )

    fun serverNotifyEnabled(): Boolean =
        plugin.config.getBoolean("server-notify.enabled", true)

    fun serverNotifyShutdownEnabled(): Boolean =
        serverNotifyEnabled() && plugin.config.getBoolean("server-notify.shutdown.enabled", true)

    fun serverNotifyShutdownMessage(): String = plugin.config.getString(
        "server-notify.shutdown.message",
        "服务器已正常关闭"
    )!!

    fun serverNotifyRestartEnabled(): Boolean =
        serverNotifyEnabled() && plugin.config.getBoolean("server-notify.restart.enabled", true)

    fun serverNotifyRestartMessage(): String = plugin.config.getString(
        "server-notify.restart.message",
        "服务器已重启完成"
    )!!

    fun serverNotifyCrashEnabled(): Boolean =
        serverNotifyEnabled() && plugin.config.getBoolean("server-notify.crash.enabled", true)

    fun serverNotifyCrashMessage(): String = plugin.config.getString(
        "server-notify.crash.message",
        "服务器意外关闭（崩溃或被强制结束），请管理员检查控制台"
    )!!

    /** 上次正常关闭后多少秒内重新启动算作一次重启。 */
    fun serverNotifyRestartWindow(): Long =
        plugin.config.getLong("server-notify.restart-window", 180L).coerceIn(0L, 3600L)

    // ---------------------------------------------------------------- 在线列表渲染

    fun onlineListEnabled(): Boolean =
        plugin.config.getBoolean("online-list.enabled", true)

    fun onlineListPageSize(): Int =
        plugin.config.getInt("online-list.page-size", 27).coerceIn(1, 300)

    /** 图片顶部标题，可直接配置 MiniMessage、§ 或 & 颜色码。 */
    fun onlineListTitle(): String = plugin.config.getString("online-list.title")
        ?.takeIf(String::isNotBlank) ?: "<gradient:#62d6df:#ad9cff>在线列表</gradient>"

    fun onlineListAdminPermission(): String =
        plugin.config.getString("online-list.admin-permission", "").orEmpty()

    fun onlineListSkinEnabled(): Boolean =
        plugin.config.getBoolean("online-list.skin.enabled", true)

    /** null = auto (runtime classes decide); explicit values are for hybrid forks. */
    fun serverModeOverride(): ServerMode? = ServerMode.parse(plugin.config.getString("compatibility.server-mode", "auto"))

    /** In offline mode the server cannot own real textures, so sites would only return lookalikes. */
    fun offlineDefaultSkins(): Boolean =
        plugin.config.getBoolean("online-list.skin.offline-default-skins", true)

    fun chatLogEnabled(): Boolean = plugin.config.getBoolean("chat-log.enabled", true)
    fun chatLogKeep(): Int = plugin.config.getInt("chat-log.keep", 300).coerceIn(30, 5000)
    fun chatLogPageSize(): Int = plugin.config.getInt("chat-log.page-size", 30).coerceIn(5, 100)
    fun chatLogMaxLength(): Int = plugin.config.getInt("chat-log.max-length", 80).coerceIn(20, 300)
    fun chatLogCooldownSeconds(): Long = plugin.config.getLong("chat-log.cooldown-seconds", 3).coerceIn(0, 60)

    fun onlineListSkinTimeoutMs(): Int {
        val c = plugin.config
        val legacyConnect = c.getInt("online-list.skin.connect-timeout-ms", 0)
        val legacyRead = c.getInt("online-list.skin.read-timeout-ms", 0)
        val configured = when {
            c.contains("online-list.skin.timeout-ms", true) -> c.getInt("online-list.skin.timeout-ms", 5000)
            legacyConnect > 0 || legacyRead > 0 -> maxOf(legacyConnect, legacyRead)
            else -> 5000
        }
        return configured.coerceIn(500, 15000)
    }

    fun onlineListSkinCacheSize(): Int =
        plugin.config.getInt("online-list.skin.cache-size", 200).coerceAtLeast(8)

    fun onlineListSkinDownloadThreads(): Int =
        plugin.config.getInt("online-list.skin.download-threads", 4).coerceIn(1, 12)

    fun onlineListCooldownSeconds(): Long =
        plugin.config.getLong("online-list.cooldown-seconds", 3L).coerceAtLeast(0L)

    fun onlineListRenderColumns(): Int {
        val c = plugin.config
        val path = when {
            c.contains("online-list.columns", true) -> "online-list.columns"
            c.contains("online-list.render.columns", true) -> "online-list.render.columns"
            else -> "online-list.columns"
        }
        return c.getInt(path, 3).coerceIn(1, 3)
    }

    /** 仅显示主动配置的连接地址，不自动探测，不回退到 MOTD 查询地址。 */
    fun onlineListAddress(): String {
        val c = plugin.config
        val path = when {
            c.contains("online-list.address", true) -> "online-list.address"
            c.contains("online-list.display.address", true) -> "online-list.display.address"
            else -> "online-list.address"
        }
        return c.getString(path, "").orEmpty().trim()
    }

    /** 是否显示 LuckPerms 前缀（称号）。 */
    fun onlineListBrand():String=plugin.config.getString("online-list.display.core-name","").orEmpty()
    fun onlineListPrefixTemplate():String=plugin.config.getString("online-list.display.prefix-format","").orEmpty()
    fun onlineListSuffixTemplate():String=plugin.config.getString("online-list.display.suffix-format","").orEmpty()

    fun onlineListShowPrefix(): Boolean =
        plugin.config.getBoolean("online-list.display.prefix", true)

    /** 是否显示 LuckPerms 后缀。 */
    fun onlineListShowSuffix(): Boolean =
        plugin.config.getBoolean("online-list.display.suffix", true)

    /** 这些 LuckPerms 组的成员在列表中按管理员高亮。 */
    fun onlineListAdminGroups(): List<String> =
        plugin.config.getStringList("online-list.display.admin-groups").map(String::trim).filter(String::isNotEmpty)

    /**
     * 在线列表图片的自定义信息行（支持 §/hex/MiniMessage）。
     * 同时兼容写在 online-list.display.custom-lines 的旧/错位配置（并给出提示）。
     */
    fun onlineListCustomLines(): List<String> {
        val c = plugin.config
        val path = when {
            c.contains("online-list.custom-lines", true) -> "online-list.custom-lines"
            c.contains("online-list.display.custom-lines", true) -> "online-list.display.custom-lines"
            c.contains("online-list.render.custom-lines", true) -> "online-list.render.custom-lines"
            else -> "online-list.custom-lines"
        }
        return c.getStringList(path).filter { agent.text.McTextParser.plainText(it).isNotBlank() }.distinct().take(6)
    }

    fun onlineListSkinSources(): List<Map<String,String>> {
        val rows = plugin.config.getMapList("online-list.skin.sources").map { row ->
            row.entries.associate { it.key.toString() to it.value.toString() }
        }
        // Keep the old single-URL setting working without deleting it from the YAML.
        val legacy = plugin.config.getString("online-list.skin.avatar-api").orEmpty().trim()
        if (legacy.isBlank() || legacy == "https://mc-heads.net/avatar/{name}/64") {
            return rows.ifEmpty { agent.spigot.onlinelist.SkinSources.defaults() }
        }
        if (rows.any { it["url"] == legacy }) return rows
        return listOf(mapOf("type" to "avatar", "url" to legacy)) + rows
    }

    /** 单张图片最多渲染的玩家数；超出部分用 Markdown 文字列表补全。 */
    fun onlineListMaxRenderPlayers(): Int =
        plugin.config.getInt("online-list.max-render-players", 27).coerceIn(1, 200)

    fun onlineListRenderFontFamily(): String =
        plugin.config.getString("online-list.render.font-family", "").orEmpty()

    fun onlineListRenderFooterText(): String {
        val c = plugin.config
        val path = when {
            c.contains("online-list.footer-text", true) -> "online-list.footer-text"
            c.contains("online-list.render.footer-text", true) -> "online-list.render.footer-text"
            else -> "online-list.footer-text"
        }
        return c.getString(path, "Powered by HuHoBot").orEmpty()
    }

    fun onlineListImageMaxBytes(): Int =
        plugin.config.getInt("online-list.image-max-bytes", 20 * 1024 * 1024)

    fun markdownFiles(): Map<String, String> {
        val configured = plugin.config.getConfigurationSection("markdown")
            ?.getValues(false)
            ?.mapNotNull { (key, value) -> value?.toString()?.let { key to it } }
            ?.toMap()
            .orEmpty()
        return mapOf("queryOnline" to "online.md") + configured
    }

    fun whiteList(): WhiteList = WhiteList(
        addCommand = plugin.config.getString(
            "whitelist.add-command",
            "whitelist add {name}"
        )!!,
        delCommand = plugin.config.getString(
            "whitelist.del-command",
            "whitelist remove {name}"
        )!!
    )

    fun motd(): Motd = Motd(
        serverIP = plugin.config.getString("motd.server-ip", "127.0.0.1")!!,
        serverPort = plugin.config.getInt("motd.server-port", plugin.server.port),
        api = plugin.config.getString("motd.api")?.takeIf(String::isNotBlank)
            ?: "https://motd.minebbs.com/api/status?ip={ip}&stype=auto",
        text = plugin.config.getString("motd.text", "")!!,
        postImg = plugin.config.getBoolean("motd.post-img", true),
        useMarkdown = plugin.config.getBoolean("motd.use-markdown", true)
    )

    fun motdText(): String = plugin.config.getString("motd.text", "") ?: ""

    fun memberCheckEnabled(): Boolean = plugin.config.getBoolean("binding.member-check.enabled", false)

    fun memberCheckIntervalMinutes(): Int = plugin.config.getInt("binding.member-check.interval-minutes", 30)

    fun memberCheckNotifyGroup(): Boolean = plugin.config.getBoolean("binding.member-check.notify-group", true)

    fun blacklistOpenIds(): List<String> =
        plugin.config.getStringList("moderation.blacklist").map(String::trim).filter(String::isNotEmpty)

    fun blacklistBlockMessages(): Boolean = plugin.config.getBoolean("moderation.block-messages", true)

    fun performanceNotifyEnabled(): Boolean =
        plugin.config.getBoolean("server-notify.performance.enabled", true)

    fun performanceTpsThreshold(): Double =
        plugin.config.getDouble("server-notify.performance.tps-threshold", 15.0)

    fun performanceMemoryThreshold(): Double =
        plugin.config.getDouble("server-notify.performance.memory-threshold", 0.9)

    /** 发送策略：auto=被动优先(默认)，active=总是主动。 */
    fun sendPolicy(): String =
        (plugin.config.getString("message.send-policy", "auto") ?: "auto").trim().lowercase().takeIf { it == "active" } ?: "auto"

    fun groupPassiveReplyLimit(groupOpenId: String): Int =
        if (groupOpenId in plugin.config.getStringList("message.passive-reply.enhanced-groups")) 50 else 5

    fun motdServerIp(): String = plugin.config.getString("motd.server-ip", "127.0.0.1") ?: "127.0.0.1"

    fun motdServerPort(): Int = plugin.config.getInt("motd.server-port", plugin.server.port)

    fun filterRegexList(): List<String> = plugin.config.getStringList("filter-regex")

    fun adminMode(): AdminMode =
        AdminMode.from(plugin.config.getString("admin.mode")) ?: AdminMode.BOTH

    fun adminOpenIds(): List<String> = plugin.config.getStringList("admin.openids")

    fun fullForwardingByDefault(): Boolean =
        plugin.config.getBoolean("features.full-amount", false)

    /** 通配默认开关：commands.'*'.enable（缺省 true）。 */
    fun commandWildcardEnabled(): Boolean = plugin.config.getBoolean("commands.'*'.enable", true)

    /** 背包图片材质包：data/inventory-textures/ 下的 zip/目录文件名；空 = 合并全部。 */
    fun texturePack(): String = plugin.config.getString("inventory.render.texture-pack", "")?.trim().orEmpty()

    /** 读取命令的群白/黑名单（自动兼容单值写法）。 */
    fun commandGroupList(path: String): List<String> {
        if (plugin.config.isList(path)) return plugin.config.getStringList(path)
        val single = plugin.config.getString(path, "")?.trim().orEmpty()
        return if (single.isEmpty()) emptyList() else listOf(single)
    }

    fun commandSwitches(): Map<String, Boolean> {
        val commandSection = plugin.config.getConfigurationSection("commands") ?: return emptyMap()
        return commandSection.getKeys(false).associateWith { commandName ->
            plugin.config.getBoolean("commands.$commandName.enable",
                plugin.config.getBoolean("commands.$commandName", true))
        }
    }

    fun commandMenuSwitches(): Map<String, Boolean> {
        val commandSection = plugin.config.getConfigurationSection("commands") ?: return emptyMap()
        return commandSection.getKeys(false).associateWith { commandName ->
            val path = "commands.$commandName"
            val default = commandName !in COMMANDS_HIDDEN_FROM_MENU
            val settings = plugin.config.getConfigurationSection(path)
            if (settings == null) {
                // 简单布尔值格式：commands.xxx: true/false
                val enabled = plugin.config.getBoolean(path, true)
                if (!enabled) false else default
            } else {
                // 复杂格式：commands.xxx.pushMenu: true
                val pushMenu = settings.get("pushMenu")
                when (pushMenu) {
                    is Boolean -> pushMenu
                    is Number -> pushMenu.toInt() != 0
                    is String -> pushMenu.toBooleanStrictOrNull() ?: default
                    else -> default
                }
            }
        }
    }

    fun commandMenuPriorities(): Map<String, Int> {
        val section = plugin.config.getConfigurationSection("commands") ?: return emptyMap()
        return section.getKeys(false).associateWith { commandName ->
            plugin.config.getInt("commands.$commandName.priority", if (commandName == "agent") 0 else 100)
                .coerceIn(0, 999)
        }
    }

    fun showAdminCommandsInMenu(): Boolean =
        plugin.config.getBoolean("command-panel.show-admin-commands", true)

    fun isUpdateCheckEnabled(): Boolean =
        plugin.config.getBoolean("update-check.enabled", true)

    fun updateCheckUrls(): String = plugin.config.getString("update-check.url", "").orEmpty()

    fun isPlaceholderApiEnabled(): Boolean =
        plugin.config.getBoolean("placeholder-api.enabled", true)

    fun isAutoAddGroupsEnabled(): Boolean =
        plugin.config.getBoolean("bot.auto-add-groups", true)

    fun auditBaseUrl(): String? =
        aiGetString("audit.base-url")?.takeIf(String::isNotBlank)

    fun auditApiKey(): String? =
        aiGetString("audit.api-key")?.takeIf(String::isNotBlank)

    fun auditModel(): String? =
        aiGetString("audit.model")?.takeIf(String::isNotBlank)

    fun moderationAiReviewEnabled(): Boolean =
        plugin.config.getBoolean("moderation.sensitive-words.ai-review", false)

    fun moderationAutoRecallEnabled(): Boolean =
        plugin.config.getBoolean("moderation.sensitive-words.auto-recall", false)

    fun moderationAllowNone(): Boolean =
        plugin.config.getBoolean("moderation.sensitive-words.allow-none", false)

    fun moderationNotifyUser(): Boolean =
        plugin.config.getBoolean("moderation.sensitive-words.notify-user", false)

    fun agentMemoryEnabled(): Boolean =
        aiGetBoolean("agent.memory.enabled", true)

    fun agentMemoryMaxItems(): Int =
        aiGetInt("agent.memory.max-items", 200)

    fun bindingCardEnabled(): Boolean =
        plugin.config.getBoolean("binding.card.enabled", true)

    fun dailyReportEnabled(): Boolean =
        plugin.config.getBoolean("daily-report.enabled", false)

    fun dailyReportTime(): String =
        plugin.config.getString("daily-report.time", "08:00")?.trim().orEmpty().ifBlank { "08:00" }

    fun agentExtraHeaders(): Map<String, String> {
        val section = aiGetSection("agent.headers") ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (key in section.getKeys(false)) {
            section.getString(key)?.takeIf(String::isNotBlank)?.let { out[key] = it }
        }
        return out
    }

    fun customCommands(): List<CustomCommandDetail> =
        plugin.config.getMapList("custom-commands").mapNotNull(::parseCustomCommand)

    fun agentEnabled(): Boolean = aiGetBoolean("agent.enabled", false)
    fun agentBaseUrl(): String? = aiGetString("agent.base-url")?.takeIf(String::isNotBlank)
    fun agentApiKey(): String? = aiGetString("agent.api-key")?.takeIf(String::isNotBlank)
    fun agentModel(): String? = aiGetString("agent.model")?.takeIf(String::isNotBlank)
    fun agentCommandMode(): AgentCommandMode =
        AgentCommandMode.from(aiGetString("agent.command-mode")) ?: AgentCommandMode.MANUAL

    fun agentMaxTokens(): Int = aiGetInt("agent.max-tokens", 0)

    fun agentTimeoutSeconds(): Int = aiGetInt("agent.timeout-seconds", 120)

    fun agentMaxSteps(): Int = aiGetInt("agent.max-steps", 15).coerceIn(1, 100)

    fun agentMaxWaitSeconds(): Int = aiGetInt("agent.max-wait-seconds", 300).coerceIn(1, 86_400)

    // ── 存储语言调试 ──

    fun storageType(): String = plugin.config.getString("storage.type", "sqlite") ?: "sqlite"

    fun language(): String = plugin.config.getString("language", "zh_CN") ?: "zh_CN"

    fun debugEnabled(): Boolean = plugin.config.getBoolean("debug", false)

    /** 读取二级字符串映射表（如 command-aliases.map）。 */
    private fun readStringMap(path: String): Map<String, String> {
        val section = plugin.config.getConfigurationSection(path) ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (key in section.getKeys(false)) {
            section.getString(key)?.trim()?.takeIf(String::isNotEmpty)?.let { out[key.trim()] = it }
        }
        return out
    }

    fun commandAliasMap(): Map<String, String> = readStringMap("command-aliases.map")

    fun commandAliasRename(): Map<String, String> = readStringMap("command-aliases.rename")

    // ── Agent 扩展 ──

    fun agentSystemPrompt(): String = aiAgentSystemPrompt().ifBlank { aiGetString("agent.system-prompt", "") ?: "" }

    fun agentTools(): List<String> =
        (plugin.config.getList("agent.tools") ?: emptyList<Any>()).mapNotNull { it?.toString()?.trim() }
            .filter(String::isNotEmpty)

    fun agentSearchProvider(): String = aiGetString("agent.search.provider", "").orEmpty().ifBlank { aiGetString("search.provider", "").orEmpty() }

    fun agentSearchApiUrl(): String = aiGetString("agent.search.api-url", "").orEmpty().ifBlank { aiGetString("search.api-url", "").orEmpty() }

    fun agentSearchApiKey(): String = aiGetString("agent.search.api-key", "").orEmpty().ifBlank { aiGetString("search.api-key", "").orEmpty() }

    // ── 群员聊天 AI ──

    fun chatAiEnabled(): Boolean = aiGetBoolean("chat-ai.enabled", false)

    fun chatAiBaseUrl(): String? = aiGetString("chat-ai.base-url")?.takeIf(String::isNotBlank)

    fun chatAiApiKey(): String? = aiGetString("chat-ai.api-key")?.takeIf(String::isNotBlank)

    fun chatAiModel(): String? = aiGetString("chat-ai.model")?.takeIf(String::isNotBlank)

    fun chatAiTrigger(): String = aiGetString("chat-ai.trigger", "ai") ?: "ai"

    // ── TTS ──
    fun ttsEnabled(): Boolean = aiGetBoolean("tts.enabled", false)
    fun ttsBaseUrl(): String = aiGetString("tts.base-url", "https://api.xiaomimimo.com/v1") ?: "https://api.xiaomimimo.com/v1"
    fun ttsApiKey(): String = aiGetString("tts.api-key", "") ?: ""
    fun ttsPublicBaseUrl(): String = aiGetString("tts.public-base-url", "") ?: ""
    fun ttsFormat(): String = aiGetString("tts.format", "wav") ?: "wav"
    fun ttsPresetModel(): String = aiGetString("tts.preset-model", "") ?: ""
    fun ttsNaturalModel(): String = aiGetString("tts.natural-model", "") ?: ""
    fun ttsCloneModel(): String = aiGetString("tts.clone-model", "") ?: ""
    fun ttsPresetDefaultVoice(): String = aiGetString("tts.preset-default-voice", "mimo_default") ?: "mimo_default"
    fun ttsNaturalDefaultVoice(): String = aiGetString("tts.natural-default-voice", "温柔亲切的中文女声") ?: "温柔亲切的中文女声"
    fun ttsCloneVoicesDir(): String = aiGetString("tts.clone-voices-dir", "tts-voices") ?: "tts-voices"
    fun ttsCloneDefaultVoice(): String = aiGetString("tts.clone-default-voice", "") ?: ""
    fun ttsMaxPerTurn(): Int = aiGetInt("tts.max-per-turn", 2)

    /** 语音上传方式：url=需要 public-base-url；qq-upload=尝试通过 QQ 上传（暂受限） */
    fun getTtsUploadMode(): String = aiGetString("tts.upload-mode", "url")?.trim().orEmpty()

    fun chatAiThink(): Boolean = aiGetBoolean("chat-ai.think", false)

    fun chatAiThinkLevel(): String = aiGetString("chat-ai.think-level", "") ?: ""

    fun chatAiThinkParam(): String = aiGetString("chat-ai.think-param", "reasoning_effort") ?: "reasoning_effort"

    fun chatAiSystemPrompt(): String = aiChatSystemPrompt().ifBlank { aiGetString("chat-ai.system-prompt", "") ?: "" }

    fun chatAiTools(): List<String> =
        (plugin.config.getList("chat-ai.tools") ?: emptyList<Any>()).mapNotNull { it?.toString()?.trim() }
            .filter(String::isNotEmpty)

    fun chatAiMaxContext(): Int = aiGetInt("chat-ai.max-context", 30)

    fun chatAiCompressTarget(): Int = aiGetInt("chat-ai.compress.target", 4000)

    fun chatAiCompressKeep(): Int = aiGetInt("chat-ai.compress.keep", 20)

    fun chatAiSearchProvider(): String = aiGetString("chat-ai.search.provider", "").orEmpty().ifBlank { aiGetString("search.provider", "").orEmpty() }

    fun chatAiSearchApiUrl(): String = aiGetString("chat-ai.search.api-url", "").orEmpty().ifBlank { aiGetString("search.api-url", "").orEmpty() }

    fun chatAiSearchApiKey(): String = aiGetString("chat-ai.search.api-key", "").orEmpty().ifBlank { aiGetString("search.api-key", "").orEmpty() }

    // ── 全局搜索 ──

    fun searchProvider(): String = aiGetString("search.provider", "none") ?: "none"

    fun searchApiUrl(): String = aiGetString("search.api-url", "") ?: ""

    fun searchApiKey(): String = aiGetString("search.api-key", "") ?: ""

    fun searchResultCount(): Int = aiGetInt("search.result-count", 5).coerceIn(1, 10)

    fun searchFetchPages(): Boolean = aiGetBoolean("search.fetch-pages", false)

    fun searchJsCode(): String = aiGetString("search.js-code", "") ?: ""

    // ── 网络代理 ──

    fun proxyEnabled(): Boolean = plugin.config.getBoolean("network.proxy.enabled", false)

    fun proxyType(): String = plugin.config.getString("network.proxy.type", "http") ?: "http"

    fun proxyHost(): String = plugin.config.getString("network.proxy.host", "") ?: ""

    fun proxyPort(): Int = plugin.config.getInt("network.proxy.port", 8080)

    // ── 入群自动审批 ──

    fun joinApproveEnabled(): Boolean = plugin.config.getBoolean("join-approve.enabled", false)

    fun joinApproveIntervalSeconds(): Int = plugin.config.getInt("join-approve.interval-seconds", 30)

    fun proxyBridgeEnabled(): Boolean = plugin.config.getBoolean("proxy-bridge.enabled", false)

    fun joinApproveStrategies(): List<com.alibaba.fastjson.JSONObject> =
        plugin.config.getMapList("join-approve.strategies").mapNotNull { map ->
            val obj = com.alibaba.fastjson.JSONObject()
            for ((k, v) in map) {
                if (k is String) obj[k] = v
            }
            if (obj.getString("mode").isNullOrBlank()) null else obj
        }

    fun isAgentFetchResultHidden(): Boolean =
        aiGetBoolean("agent.hide-fetch-results", true)

    fun agentThink(): Boolean = aiGetBoolean("agent.think", false)

    fun agentThinkVisibility(): String =
        aiGetString("agent.think-visibility")?.takeIf { it.isNotBlank() } ?: "log"

    fun agentThinkLevel(): String = aiGetString("agent.think-level").orEmpty()

    fun agentThinkParam(): String =
        aiGetString("agent.think-param")?.takeIf { it.isNotBlank() } ?: "reasoning_effort"

    fun agentThinkGuide(): Boolean = aiGetBoolean("agent.think-guide", false)

    fun agentThinkGuidePrompt(): String = aiGetString("agent.think-guide-prompt").orEmpty()

    fun agentCompressTarget(): Int = aiGetInt("agent.context.compress.target", 4000)

    fun agentCompressKeep(): Int = aiGetInt("agent.context.compress.keep", 20)

    fun agentCompressPrompt(): String = aiGetString("agent.context.compress.prompt").orEmpty()

    fun agentTruncateDrop(): Int = aiGetInt("agent.context.truncate.drop", 10)

    fun bindingRequireGameVerification(): Boolean =
        plugin.config.getBoolean("binding.require-game-verification", true)

    /** 一个 QQ 号最多可绑定的角色数；默认 1，与旧版行为一致。 */
    fun maxBindings(): Int = plugin.config.getInt("binding.max-bindings", 1).coerceIn(1, 100)

    fun isForceBindEnabled(): Boolean = plugin.config.getBoolean("binding.force-bind", false)

    fun forceBindGroups(): List<String> =
        plugin.config.getStringList("binding.force-bind-groups").map { it.trim() }.filter { it.isNotEmpty() }

    fun verifyExemptPlayers(): List<String> =
        plugin.config.getStringList("binding.verify-exempt").map { it.trim() }.filter { it.isNotEmpty() }

    fun customInventoryBackgroundEnabled(): Boolean =
        plugin.config.getBoolean("inventory.render.custom-background.enabled", false)

    fun customInventoryBackgroundFile(): String =
        plugin.config.getString("inventory.render.custom-background.inventory-file", "inventory.png")!!

    fun customEnderChestBackgroundFile(): String =
        plugin.config.getString("inventory.render.custom-background.ender-chest-file", "")!!

    fun customInventoryBackgroundFit(): String =
        plugin.config.getString("inventory.render.custom-background.fit", "cover")!!

    fun commandBlacklist(): List<String> =
        plugin.config.getStringList("command-blacklist").map { it.trim().lowercase() }.filter { it.isNotEmpty() }

    private fun parseCustomCommand(values: Map<*, *>): CustomCommandDetail? {
        val key = values["key"]?.toString()?.trim().orEmpty()
        val command = values["command"]?.toString()?.trim().orEmpty()
        val permission = values["permission"]?.toString()?.toIntOrNull() ?: 0
        val pushMenu = values["pushMenu"]?.toString()?.toBooleanStrictOrNull()
            ?: values["push-menu"]?.toString()?.toBooleanStrictOrNull()
            ?: true

        if (key.isEmpty() || command.isEmpty()) {
            plugin.logger.warning("忽略缺少 key 或 command 的自定义命令配置: $values")
            return null
        }
        return CustomCommandDetail(key, command, permission, pushMenu)
    }

    companion object {
        /** 面板容量有限，这些低频运维指令不放进按钮菜单。 */
        private val COMMANDS_HIDDEN_FROM_MENU = setOf(
            "blockMotd","unblockMotd","压缩","压缩token","压缩保留","删除信息","锁定","解除锁定"
        )



    }
}
