package agent.config

import agent.ai.AgentCommandMode
import agent.ai.AgentPrompts
import agent.provider.AdminMode
import agent.provider.ChatFormat
import agent.provider.CustomCommandDetail
import agent.provider.Motd
import agent.provider.PlayerEventFormat
import agent.provider.WhiteList
import java.io.File

/**
 * 平台无关的强类型配置读取器（从 Spigot ConfigManager 下沉）。
 *
 * 各平台适配器继承本类并实现基础读取层（raw 系与 ai 系方法），即可获得与 Spigot 版
 * 完全一致的配置语义（含 ai.yml 优先回退），WebUI schema 全字段生效。
 */
abstract class AgentConfigReader {

    /* ── 平台注入的基础读取层（raw 系列 = config.yml；ai 系列 = ai.yml 优先回退） ── */
    protected abstract fun rawStr(path: String, def: String): String
    protected abstract fun rawBool(path: String, def: Boolean): Boolean
    protected abstract fun rawInt(path: String, def: Int): Int
    protected abstract fun rawLong(path: String, def: Long): Long
    protected abstract fun rawDouble(path: String, def: Double): Double
    protected abstract fun rawStrList(path: String): List<String>
    protected abstract fun rawMapList(path: String): List<Map<*, *>>
    protected abstract fun rawAny(path: String): Any?
    protected abstract fun rawAnyList(path: String): List<Any>
    protected abstract fun rawHas(path: String, ignoreCase: Boolean = false): Boolean
    protected abstract fun rawIsList(path: String): Boolean
    protected abstract fun rawSectionKeys(path: String): List<String>
    protected abstract fun rawSectionValues(path: String): Map<String, Any?>
    protected abstract fun aiStr(path: String, def: String): String
    protected abstract fun aiBool(path: String, def: Boolean): Boolean
    protected abstract fun aiInt(path: String, def: Int): Int
    protected abstract fun aiStrList(path: String): List<String>
    protected abstract fun aiSectionKeys(path: String): List<String>
    protected abstract fun aiSectionValues(path: String): Map<String, Any?>
    protected abstract fun aiHas(path: String): Boolean
    protected abstract fun cfgWarn(msg: String)
    protected abstract fun cfgInfo(msg: String)
    protected abstract fun fallbackServerPort(): Int
    protected abstract val dataDir: File
    protected abstract val changedOnActivation: Set<String>

    /* ── 原平台实现下沉：基于抽象层的通用实现 ── */

    open fun commandSwitches(): Map<String, Boolean> {
        val out = mutableMapOf<String, Boolean>()
        for (commandName in rawSectionKeys("commands")) {
            out[commandName] = rawBool("commands." + commandName + ".enable",
                rawBool("commands." + commandName, true))
        }
        return out
    }

    open fun commandMenuSwitches(): Map<String, Boolean> {
        val out = mutableMapOf<String, Boolean>()
        for (commandName in rawSectionKeys("commands")) {
            val path = "commands." + commandName
            if (rawBool(path + ".menu-hidden", commandName in COMMANDS_HIDDEN_FROM_MENU)) continue
            out[commandName] = rawBool(path + ".pushMenu", true)
        }
        return out
    }

    open fun commandMenuPriorities(): Map<String, Int> {
        val out = mutableMapOf<String, Int>()
        for (commandName in rawSectionKeys("commands")) {
            val prio = rawInt("commands." + commandName + ".menu-priority", 0)
            if (prio != 0) out[commandName] = prio
        }
        return out
    }

    open fun markdownFiles(): Map<String, String> {
        val out = mutableMapOf<String, String>()
        for ((key, value) in rawSectionValues("markdown")) {
            value?.toString()?.let { out[key] = it }
        }
        return out
    }

    open fun readStringMap(path: String): Map<String, String> {
        val out = mutableMapOf<String, String>()
        for ((key, value) in rawSectionValues(path)) {
            value?.toString()?.let { out[key] = it }
        }
        return out
    }

protected open fun aiGetString(path: String, def: String = ""): String =
        if (aiHas(path)) aiStr(path, def) else rawStr(path, def)


protected open fun aiGetBoolean(path: String, def: Boolean = false): Boolean =
        if (aiHas(path)) aiBool(path, def) else rawBool(path, def)


protected open fun aiGetInt(path: String, def: Int = 0): Int =
        if (aiHas(path)) aiInt(path, def) else rawInt(path, def)


protected open fun aiGetStringList(path: String): List<String> =
        if (aiHas(path)) aiStrList(path) else rawStrList(path)


protected open fun aiGetMapList(path: String): List<Map<*, *>> =
        rawMapList(path)


    private fun aiList(path: String): List<String> =
        aiStrList(path).map { it.trim() }.filter { it.isNotEmpty() }

    private fun aiString(path: String): String = aiStr(path, "")?.trim().orEmpty()

    open fun aiAgentKeys(): List<String> = aiList("agent.keys")

    open fun aiAgentFallbackModels(): List<String> = aiList("agent.fallback-models")

    open fun aiAgentBackupBaseUrl(): String? = aiString("agent.backup-api.base-url").takeIf { it.isNotEmpty() }

    open fun aiAgentBackupKeys(): List<String> = aiList("agent.backup-api.keys")

    open fun aiAgentBackupModel(): String? = aiString("agent.backup-api.model").takeIf { it.isNotEmpty() }

    open fun aiAgentWhitelist(): List<String> = aiList("agent.whitelist")

    open fun aiAgentBlacklist(): List<String> = aiList("agent.blacklist")

    open fun aiAgentMemoryGraphEnabled(): Boolean = aiBool("agent.memory-graph.enabled", false)

    open fun aiAgentMemoryBank(): String = aiString("agent.memory-graph.bank").ifEmpty { "default" }

    open fun aiAgentMemoryGraphInject(): Int = aiInt("agent.memory-graph.inject", 0)

    // ── 跨服务端桥（bridge）──

    open fun bridgePort(): Int = rawInt("bridge.port", 0)

    open fun bridgeToken(): String = rawStr("bridge.token", "")?.trim().orEmpty()

    open fun bridgeAllowCommands(): Boolean = rawBool("bridge.allow-commands", false)

    /** ai.yml params 原始字符串；null = 未配置。 */

    open fun aiParam(path: String): String? = aiGetString(path).takeIf { it.isNotBlank() && it != "null" }

    // ── ai.yml media 节：OCR / ASR / 图像生成 ──

    open fun aiOcrBaseUrl(): String? = aiString("media.ocr.base-url").takeIf { it.isNotEmpty() }

    open fun aiOcrApiKey(): String? = aiString("media.ocr.api-key").takeIf { it.isNotEmpty() }

    open fun aiOcrModel(): String? = aiString("media.ocr.model").takeIf { it.isNotEmpty() }

    open fun aiAsrBaseUrl(): String? = aiString("media.asr.base-url").takeIf { it.isNotEmpty() }

    open fun aiAsrApiKey(): String? = aiString("media.asr.api-key").takeIf { it.isNotEmpty() }

    open fun aiAsrModel(): String? = aiString("media.asr.model").takeIf { it.isNotEmpty() }

    open fun aiImageGenBaseUrl(): String? = aiString("media.image-gen.base-url").takeIf { it.isNotEmpty() }

    open fun aiImageGenApiKey(): String? = aiString("media.image-gen.api-key").takeIf { it.isNotEmpty() }

    open fun aiImageGenModel(): String? = aiString("media.image-gen.model").takeIf { it.isNotEmpty() }

    open fun aiChatKeys(): List<String> = aiList("chat-ai.keys")

    open fun aiChatFallbackModels(): List<String> = aiList("chat-ai.fallback-models")

    open fun aiChatBackupBaseUrl(): String? = aiString("chat-ai.backup-api.base-url").takeIf { it.isNotEmpty() }

    open fun aiChatBackupKeys(): List<String> = aiList("chat-ai.backup-api.keys")

    open fun aiChatBackupModel(): String? = aiString("chat-ai.backup-api.model").takeIf { it.isNotEmpty() }

    open fun aiChatWhitelist(): List<String> = aiList("chat-ai.whitelist")

    open fun aiChatBlacklist(): List<String> = aiList("chat-ai.blacklist")

    /** 聊天 AI 上下文条数：0 = 跟随 config.yml。 */

    open fun aiChatMaxContext(): Int = aiInt("chat-ai.max-context", 0)
    /** 非空时覆盖 config.yml 的聊天 AI 系统提示词。 */

    open fun aiChatSystemPrompt(): String = aiString("chat-ai.system-prompt")
    /** 非空时覆盖 config.yml 的 Agent 系统提示词。 */

    open fun aiAgentSystemPrompt(): String = aiString("agent.system-prompt")

    /** Parsing and disk work happen on the IO worker; publication is just a reference swap. */


    open fun botAppId(): String = rawStr("bot.app-id", "").orEmpty()

    open fun botSecret(): String = rawStr("bot.secret", "").orEmpty()

    open fun botName(): String = rawStr("bot.name", "HuHoBot") ?: "HuHoBot"
    /** 返回服主配置的原始名称；图片渲染器解析颜色，游戏提示在发送前转成 § 码。 */

    open fun serverName(): String = rawStr("serverName", "")?.takeIf(String::isNotBlank) ?: botName()

    open fun groupOpenIds(): List<String> = rawStrList("bot.groups")

    /** 群连续多次发送失败（已解散/机器人被移出）后自动移出 bot.groups，并保留配置备份。 */

    open fun suppressQqBotConsoleOutput(): Boolean =
        rawBool("bot.suppress-console-output", true)

    open fun commandSender(): String = rawStr("command-sender", "Hybrid")!!

    open fun chatFormat(): ChatFormat = ChatFormat(
        fromGame = rawStr("chat-format.from-game", "[游戏] {name}: {message}")!!,
        fromGroup = rawStr("chat-format.from-group", "[QQ] {name}: {message}")!!,
        postChat = rawBool("chat-format.post-chat", true),
        startWith = rawStr("chat-format.start-with", "")!!,
        stripColourCodes = rawBool("chat-format.strip-colour-codes", true)
    )

    open fun playerEventFormat(): PlayerEventFormat = PlayerEventFormat(
        joinEnabled = rawBool("player-events.join.enabled", true),
        joinFormat = rawStr(
            "player-events.join.format",
            "[游戏] {name} 加入了服务器"
        )!!,
        quitEnabled = rawBool("player-events.quit.enabled", true),
        quitFormat = rawStr(
            "player-events.quit.format",
            "[游戏] {name} 离开了服务器"
        )!!,
        alwaysForward = rawBool("player-events.always-forward", false),
        deathEnabled = rawBool("player-events.death.enabled", true),
        deathFormat = rawStr(
            "player-events.death.format",
            "[游戏] {message}"
        )!!
    )

    open fun serverNotifyEnabled(): Boolean =
        rawBool("server-notify.enabled", true)

    open fun serverNotifyShutdownEnabled(): Boolean =
        serverNotifyEnabled() && rawBool("server-notify.shutdown.enabled", true)

    open fun serverNotifyShutdownMessage(): String = rawStr(
        "server-notify.shutdown.message",
        "服务器已正常关闭"
    )!!

    open fun serverNotifyRestartEnabled(): Boolean =
        serverNotifyEnabled() && rawBool("server-notify.restart.enabled", true)

    open fun serverNotifyRestartMessage(): String = rawStr(
        "server-notify.restart.message",
        "服务器已重启完成"
    )!!

    open fun serverNotifyCrashEnabled(): Boolean =
        serverNotifyEnabled() && rawBool("server-notify.crash.enabled", true)

    open fun serverNotifyCrashMessage(): String = rawStr(
        "server-notify.crash.message",
        "服务器意外关闭（崩溃或被强制结束），请管理员检查控制台"
    )!!

    /** 上次正常关闭后多少秒内重新启动算作一次重启。 */

    open fun serverNotifyRestartWindow(): Long =
        rawLong("server-notify.restart-window", 180L).coerceIn(0L, 3600L)

    // ---------------------------------------------------------------- 在线列表渲染

    open fun onlineListEnabled(): Boolean =
        rawBool("online-list.enabled", true)

    open fun onlineListPageSize(): Int =
        rawInt("online-list.page-size", 27).coerceIn(1, 300)

    /** 图片顶部标题，可直接配置 MiniMessage、§ 或 & 颜色码。 */

    open fun onlineListTitle(): String = rawStr("online-list.title", "")
        ?.takeIf(String::isNotBlank) ?: "<gradient:#62d6df:#ad9cff>在线列表</gradient>"

    open fun onlineListAdminPermission(): String =
        rawStr("online-list.admin-permission", "").orEmpty()

    open fun onlineListSkinEnabled(): Boolean =
        rawBool("online-list.skin.enabled", true)

    /** null = auto (runtime classes decide); explicit values are for hybrid forks. */

    open fun offlineDefaultSkins(): Boolean =
        rawBool("online-list.skin.offline-default-skins", true)

    open fun chatLogEnabled(): Boolean = rawBool("chat-log.enabled", true)

    open fun chatLogKeep(): Int = rawInt("chat-log.keep", 300).coerceIn(30, 5000)

    open fun chatLogPageSize(): Int = rawInt("chat-log.page-size", 30).coerceIn(5, 100)

    open fun chatLogMaxLength(): Int = rawInt("chat-log.max-length", 80).coerceIn(20, 300)

    open fun chatLogCooldownSeconds(): Long = rawLong("chat-log.cooldown-seconds", 3).coerceIn(0, 60)

    open fun onlineListSkinTimeoutMs(): Int {
        val legacyConnect = rawInt("online-list.skin.connect-timeout-ms", 0)
        val legacyRead = rawInt("online-list.skin.read-timeout-ms", 0)
        val configured = when {
            rawHas("online-list.skin.timeout-ms", true) -> rawInt("online-list.skin.timeout-ms", 5000)
            legacyConnect > 0 || legacyRead > 0 -> maxOf(legacyConnect, legacyRead)
            else -> 5000
        }
        return configured.coerceIn(500, 15000)
    }

    open fun onlineListSkinCacheSize(): Int =
        rawInt("online-list.skin.cache-size", 200).coerceAtLeast(8)

    open fun onlineListSkinDownloadThreads(): Int =
        rawInt("online-list.skin.download-threads", 4).coerceIn(1, 12)

    open fun onlineListCooldownSeconds(): Long =
        rawLong("online-list.cooldown-seconds", 3L).coerceAtLeast(0L)

    open fun onlineListRenderColumns(): Int {
        val path = when {
            rawHas("online-list.columns", true) -> "online-list.columns"
            rawHas("online-list.render.columns", true) -> "online-list.render.columns"
            else -> "online-list.columns"
        }
        return rawInt(path, 3).coerceIn(1, 3)
    }

    /** 仅显示主动配置的连接地址，不自动探测，不回退到 MOTD 查询地址。 */

    open fun onlineListAddress(): String {
        val path = when {
            rawHas("online-list.address", true) -> "online-list.address"
            rawHas("online-list.display.address", true) -> "online-list.display.address"
            else -> "online-list.address"
        }
        return rawStr(path, "").orEmpty().trim()
    }

    /** 是否显示 LuckPerms 前缀（称号）。 */

    open fun onlineListBrand():String=rawStr("online-list.display.core-name","").orEmpty()

    open fun onlineListPrefixTemplate():String=rawStr("online-list.display.prefix-format","").orEmpty()

    open fun onlineListSuffixTemplate():String=rawStr("online-list.display.suffix-format","").orEmpty()

    open fun onlineListShowPrefix(): Boolean =
        rawBool("online-list.display.prefix", true)

    /** 是否显示 LuckPerms 后缀。 */

    open fun onlineListShowSuffix(): Boolean =
        rawBool("online-list.display.suffix", true)

    /** 这些 LuckPerms 组的成员在列表中按管理员高亮。 */

    open fun onlineListAdminGroups(): List<String> =
        rawStrList("online-list.display.admin-groups").map(String::trim).filter(String::isNotEmpty)

    /**
     * 在线列表图片的自定义信息行（支持 §/hex/MiniMessage）。
     * 同时兼容写在 online-list.display.custom-lines 的旧/错位配置（并给出提示）。
     */



    /** 单张图片最多渲染的玩家数；超出部分用 Markdown 文字列表补全。 */

    open fun onlineListMaxRenderPlayers(): Int =
        rawInt("online-list.max-render-players", 27).coerceIn(1, 200)

    open fun onlineListRenderFontFamily(): String =
        rawStr("online-list.render.font-family", "").orEmpty()

    open fun onlineListRenderFooterText(): String {
        val path = when {
            rawHas("online-list.footer-text", true) -> "online-list.footer-text"
            rawHas("online-list.render.footer-text", true) -> "online-list.render.footer-text"
            else -> "online-list.footer-text"
        }
        return rawStr(path, "Powered by HuHoBot").orEmpty()
    }

    open fun onlineListImageMaxBytes(): Int =
        rawInt("online-list.image-max-bytes", 20 * 1024 * 1024)

    open fun whiteList(): WhiteList = WhiteList(
        addCommand = rawStr(
            "whitelist.add-command",
            "whitelist add {name}"
        )!!,
        delCommand = rawStr(
            "whitelist.del-command",
            "whitelist remove {name}"
        )!!
    )

    open fun motd(): Motd = Motd(
        serverIP = rawStr("motd.server-ip", "127.0.0.1")!!,
        serverPort = rawInt("motd.server-port", fallbackServerPort()),
        api = rawStr("motd.api", "")?.takeIf(String::isNotBlank)
            ?: "https://motd.minebbs.com/api/status?ip={ip}&stype=auto",
        text = rawStr("motd.text", "")!!,
        postImg = rawBool("motd.post-img", true),
        useMarkdown = rawBool("motd.use-markdown", true)
    )

    open fun motdText(): String = rawStr("motd.text", "") ?: ""

    open fun memberCheckEnabled(): Boolean = rawBool("binding.member-check.enabled", false)

    open fun memberCheckIntervalMinutes(): Int = rawInt("binding.member-check.interval-minutes", 30)

    open fun memberCheckNotifyGroup(): Boolean = rawBool("binding.member-check.notify-group", true)

    open fun blacklistOpenIds(): List<String> =
        rawStrList("moderation.blacklist").map(String::trim).filter(String::isNotEmpty)

    open fun blacklistBlockMessages(): Boolean = rawBool("moderation.block-messages", true)

    open fun performanceNotifyEnabled(): Boolean =
        rawBool("server-notify.performance.enabled", true)

    open fun performanceTpsThreshold(): Double =
        rawDouble("server-notify.performance.tps-threshold", 15.0)

    open fun performanceMemoryThreshold(): Double =
        rawDouble("server-notify.performance.memory-threshold", 0.9)

    /** 发送策略：auto=被动优先(默认)，active=总是主动。 */

    open fun sendPolicy(): String =
        (rawStr("message.send-policy", "auto") ?: "auto").trim().lowercase().takeIf { it == "active" } ?: "auto"

    open fun groupPassiveReplyLimit(groupOpenId: String): Int =
        if (groupOpenId in rawStrList("message.passive-reply.enhanced-groups")) 50 else 5

    open fun motdServerIp(): String = rawStr("motd.server-ip", "127.0.0.1") ?: "127.0.0.1"

    open fun motdServerPort(): Int = rawInt("motd.server-port", fallbackServerPort())

    open fun filterRegexList(): List<String> = rawStrList("filter-regex")

    open fun adminMode(): AdminMode =
        AdminMode.from(rawStr("admin.mode", "both")) ?: AdminMode.BOTH

    open fun adminOpenIds(): List<String> = rawStrList("admin.openids")

    open fun fullForwardingByDefault(): Boolean =
        rawBool("features.full-amount", false)

    /** 通配默认开关：commands.'*'.enable（缺省 true）。 */

    open fun commandWildcardEnabled(): Boolean = rawBool("commands.'*'.enable", true)

    /** 背包图片材质包：data/inventory-textures/ 下的 zip/目录文件名；空 = 合并全部。 */

    open fun texturePack(): String = rawStr("inventory.render.texture-pack", "")?.trim().orEmpty()

    /** 读取命令的群白/黑名单（自动兼容单值写法）。 */

    open fun commandGroupList(path: String): List<String> {
        if (rawIsList(path)) return rawStrList(path)
        val single = rawStr(path, "")?.trim().orEmpty()
        return if (single.isEmpty()) emptyList() else listOf(single)
    }

    open fun showAdminCommandsInMenu(): Boolean =
        rawBool("command-panel.show-admin-commands", true)

    open fun isUpdateCheckEnabled(): Boolean =
        rawBool("update-check.enabled", true)

    open fun updateCheckUrls(): String = rawStr("update-check.url", "").orEmpty()

    open fun isPlaceholderApiEnabled(): Boolean =
        rawBool("placeholder-api.enabled", true)

    open fun isAutoAddGroupsEnabled(): Boolean =
        rawBool("bot.auto-add-groups", true)

    open fun auditBaseUrl(): String? =
        aiGetString("audit.base-url")?.takeIf(String::isNotBlank)

    open fun auditApiKey(): String? =
        aiGetString("audit.api-key")?.takeIf(String::isNotBlank)

    open fun auditModel(): String? =
        aiGetString("audit.model")?.takeIf(String::isNotBlank)

    open fun moderationAiReviewEnabled(): Boolean =
        rawBool("moderation.sensitive-words.ai-review", false)

    open fun moderationAutoRecallEnabled(): Boolean =
        rawBool("moderation.sensitive-words.auto-recall", false)

    open fun moderationAllowNone(): Boolean =
        rawBool("moderation.sensitive-words.allow-none", false)

    open fun moderationNotifyUser(): Boolean =
        rawBool("moderation.sensitive-words.notify-user", false)

    open fun agentMemoryEnabled(): Boolean =
        aiGetBoolean("agent.memory.enabled", true)

    open fun agentMemoryMaxItems(): Int =
        aiGetInt("agent.memory.max-items", 200)

    open fun bindingCardEnabled(): Boolean =
        rawBool("binding.card.enabled", true)

    open fun dailyReportEnabled(): Boolean =
        rawBool("daily-report.enabled", false)

    open fun dailyReportTime(): String =
        rawStr("daily-report.time", "08:00")?.trim().orEmpty().ifBlank { "08:00" }

    open fun agentExtraHeaders(): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for ((key, value) in aiSectionValues("agent.headers")) {
            value?.toString()?.takeIf(String::isNotBlank)?.let { out[key] = it }
        }
        return out
    }

    open fun customCommands(): List<CustomCommandDetail> =
        rawMapList("custom-commands").mapNotNull(::parseCustomCommand)

    open fun agentEnabled(): Boolean = aiGetBoolean("agent.enabled", false)

    open fun agentBaseUrl(): String? = aiGetString("agent.base-url")?.takeIf(String::isNotBlank)

    open fun agentApiKey(): String? = aiGetString("agent.api-key")?.takeIf(String::isNotBlank)

    open fun agentModel(): String? = aiGetString("agent.model")?.takeIf(String::isNotBlank)

    open fun agentCommandMode(): AgentCommandMode =
        AgentCommandMode.from(aiGetString("agent.command-mode")) ?: AgentCommandMode.MANUAL

    open fun agentMaxTokens(): Int = aiGetInt("agent.max-tokens", 0)

    open fun agentTimeoutSeconds(): Int = aiGetInt("agent.timeout-seconds", 120)

    open fun agentMaxSteps(): Int = aiGetInt("agent.max-steps", 15).coerceIn(1, 100)

    open fun agentMaxWaitSeconds(): Int = aiGetInt("agent.max-wait-seconds", 300).coerceIn(1, 86_400)

    // ── 存储语言调试 ──

    open fun storageType(): String = rawStr("storage.type", "sqlite") ?: "sqlite"

    open fun language(): String = rawStr("language", "zh_CN") ?: "zh_CN"

    open fun debugEnabled(): Boolean = rawBool("debug", false)

    /** 读取二级字符串映射表（如 command-aliases.map）。 */

    open fun commandAliasMap(): Map<String, String> = readStringMap("command-aliases.map")

    open fun commandAliasRename(): Map<String, String> = readStringMap("command-aliases.rename")

    // ── Agent 扩展 ──

    open fun agentSystemPrompt(): String = aiAgentSystemPrompt().ifBlank { aiGetString("agent.system-prompt", "") ?: "" }

    open fun agentTools(): List<String> =
        (rawAnyList("agent.tools") ?: emptyList<Any>()).mapNotNull { it?.toString()?.trim() }
            .filter(String::isNotEmpty)

    open fun agentSearchProvider(): String = aiGetString("agent.search.provider", "").orEmpty().ifBlank { aiGetString("search.provider", "").orEmpty() }

    open fun agentSearchApiUrl(): String = aiGetString("agent.search.api-url", "").orEmpty().ifBlank { aiGetString("search.api-url", "").orEmpty() }

    open fun agentSearchApiKey(): String = aiGetString("agent.search.api-key", "").orEmpty().ifBlank { aiGetString("search.api-key", "").orEmpty() }

    // ── 群员聊天 AI ──

    open fun chatAiEnabled(): Boolean = aiGetBoolean("chat-ai.enabled", false)

    open fun chatAiBaseUrl(): String? = aiGetString("chat-ai.base-url")?.takeIf(String::isNotBlank)

    open fun chatAiApiKey(): String? = aiGetString("chat-ai.api-key")?.takeIf(String::isNotBlank)

    open fun chatAiModel(): String? = aiGetString("chat-ai.model")?.takeIf(String::isNotBlank)

    open fun chatAiTrigger(): String = aiGetString("chat-ai.trigger", "ai") ?: "ai"

    // ── TTS ──

    open fun ttsEnabled(): Boolean = aiGetBoolean("tts.enabled", false)

    open fun ttsBaseUrl(): String = aiGetString("tts.base-url", "https://api.xiaomimimo.com/v1") ?: "https://api.xiaomimimo.com/v1"

    open fun ttsApiKey(): String = aiGetString("tts.api-key", "") ?: ""

    open fun ttsPublicBaseUrl(): String = aiGetString("tts.public-base-url", "") ?: ""

    open fun ttsFormat(): String = aiGetString("tts.format", "wav") ?: "wav"

    open fun ttsPresetModel(): String = aiGetString("tts.preset-model", "") ?: ""

    open fun ttsNaturalModel(): String = aiGetString("tts.natural-model", "") ?: ""

    open fun ttsCloneModel(): String = aiGetString("tts.clone-model", "") ?: ""

    open fun ttsPresetDefaultVoice(): String = aiGetString("tts.preset-default-voice", "mimo_default") ?: "mimo_default"

    open fun ttsNaturalDefaultVoice(): String = aiGetString("tts.natural-default-voice", "温柔亲切的中文女声") ?: "温柔亲切的中文女声"

    open fun ttsCloneVoicesDir(): String = aiGetString("tts.clone-voices-dir", "tts-voices") ?: "tts-voices"

    open fun ttsCloneDefaultVoice(): String = aiGetString("tts.clone-default-voice", "") ?: ""

    open fun ttsMaxPerTurn(): Int = aiGetInt("tts.max-per-turn", 2)

    /** 语音上传方式：url=需要 public-base-url；qq-upload=尝试通过 QQ 上传（暂受限） */

    open fun getTtsUploadMode(): String = aiGetString("tts.upload-mode", "url")?.trim().orEmpty()

    open fun chatAiThink(): Boolean = aiGetBoolean("chat-ai.think", false)

    open fun chatAiThinkLevel(): String = aiGetString("chat-ai.think-level", "") ?: ""

    open fun chatAiThinkParam(): String = aiGetString("chat-ai.think-param", "reasoning_effort") ?: "reasoning_effort"

    open fun chatAiSystemPrompt(): String = aiChatSystemPrompt().ifBlank { aiGetString("chat-ai.system-prompt", "") ?: "" }

    open fun chatAiTools(): List<String> =
        (rawAnyList("chat-ai.tools") ?: emptyList<Any>()).mapNotNull { it?.toString()?.trim() }
            .filter(String::isNotEmpty)

    open fun chatAiMaxContext(): Int = aiGetInt("chat-ai.max-context", 30)

    open fun chatAiCompressTarget(): Int = aiGetInt("chat-ai.compress.target", 4000)

    open fun chatAiCompressKeep(): Int = aiGetInt("chat-ai.compress.keep", 20)

    open fun chatAiSearchProvider(): String = aiGetString("chat-ai.search.provider", "").orEmpty().ifBlank { aiGetString("search.provider", "").orEmpty() }

    open fun chatAiSearchApiUrl(): String = aiGetString("chat-ai.search.api-url", "").orEmpty().ifBlank { aiGetString("search.api-url", "").orEmpty() }

    open fun chatAiSearchApiKey(): String = aiGetString("chat-ai.search.api-key", "").orEmpty().ifBlank { aiGetString("search.api-key", "").orEmpty() }

    // ── 全局搜索 ──

    open fun searchProvider(): String = aiGetString("search.provider", "none") ?: "none"

    open fun searchApiUrl(): String = aiGetString("search.api-url", "") ?: ""

    open fun searchApiKey(): String = aiGetString("search.api-key", "") ?: ""

    open fun searchResultCount(): Int = aiGetInt("search.result-count", 5).coerceIn(1, 10)

    open fun searchFetchPages(): Boolean = aiGetBoolean("search.fetch-pages", false)

    open fun searchJsCode(): String = aiGetString("search.js-code", "") ?: ""

    // ── 网络代理 ──

    open fun proxyEnabled(): Boolean = rawBool("network.proxy.enabled", false)

    open fun proxyType(): String = rawStr("network.proxy.type", "http") ?: "http"

    open fun proxyHost(): String = rawStr("network.proxy.host", "") ?: ""

    open fun proxyPort(): Int = rawInt("network.proxy.port", 8080)

    // ── 入群自动审批 ──

    open fun joinApproveEnabled(): Boolean = rawBool("join-approve.enabled", false)

    open fun joinApproveIntervalSeconds(): Int = rawInt("join-approve.interval-seconds", 30)

    open fun proxyBridgeEnabled(): Boolean = rawBool("proxy-bridge.enabled", false)

    open fun joinApproveStrategies(): List<com.alibaba.fastjson.JSONObject> =
        rawMapList("join-approve.strategies").mapNotNull { map ->
            val obj = com.alibaba.fastjson.JSONObject()
            for ((k, v) in map) {
                if (k is String) obj[k] = v
            }
            if (obj.getString("mode").isNullOrBlank()) null else obj
        }

    open fun isAgentFetchResultHidden(): Boolean =
        aiGetBoolean("agent.hide-fetch-results", true)

    open fun agentThink(): Boolean = aiGetBoolean("agent.think", false)

    open fun agentThinkVisibility(): String =
        aiGetString("agent.think-visibility")?.takeIf { it.isNotBlank() } ?: "log"

    open fun agentThinkLevel(): String = aiGetString("agent.think-level").orEmpty()

    open fun agentThinkParam(): String =
        aiGetString("agent.think-param")?.takeIf { it.isNotBlank() } ?: "reasoning_effort"

    open fun agentThinkGuide(): Boolean = aiGetBoolean("agent.think-guide", false)

    open fun agentThinkGuidePrompt(): String = aiGetString("agent.think-guide-prompt").orEmpty()

    open fun agentCompressTarget(): Int = aiGetInt("agent.context.compress.target", 4000)

    open fun agentCompressKeep(): Int = aiGetInt("agent.context.compress.keep", 20)

    open fun agentCompressPrompt(): String = aiGetString("agent.context.compress.prompt").orEmpty()

    open fun agentTruncateDrop(): Int = aiGetInt("agent.context.truncate.drop", 10)

    open fun bindingRequireGameVerification(): Boolean =
        rawBool("binding.require-game-verification", true)

    /** 一个 QQ 号最多可绑定的角色数；默认 1，与旧版行为一致。 */

    open fun maxBindings(): Int = rawInt("binding.max-bindings", 1).coerceIn(1, 100)

    open fun isForceBindEnabled(): Boolean = rawBool("binding.force-bind", false)

    open fun forceBindGroups(): List<String> =
        rawStrList("binding.force-bind-groups").map { it.trim() }.filter { it.isNotEmpty() }

    open fun verifyExemptPlayers(): List<String> =
        rawStrList("binding.verify-exempt").map { it.trim() }.filter { it.isNotEmpty() }

    open fun customInventoryBackgroundEnabled(): Boolean =
        rawBool("inventory.render.custom-background.enabled", false)

    open fun customInventoryBackgroundFile(): String =
        rawStr("inventory.render.custom-background.inventory-file", "inventory.png")!!

    open fun customEnderChestBackgroundFile(): String =
        rawStr("inventory.render.custom-background.ender-chest-file", "")!!

    open fun customInventoryBackgroundFit(): String =
        rawStr("inventory.render.custom-background.fit", "cover")!!

    open fun commandBlacklist(): List<String> =
        rawStrList("command-blacklist").map { it.trim().lowercase() }.filter { it.isNotEmpty() }

    private fun parseCustomCommand(values: Map<*, *>): CustomCommandDetail? {
        val key = values["key"]?.toString()?.trim().orEmpty()
        val command = values["command"]?.toString()?.trim().orEmpty()
        val permission = values["permission"]?.toString()?.toIntOrNull() ?: 0
        val pushMenu = values["pushMenu"]?.toString()?.toBooleanStrictOrNull()
            ?: values["push-menu"]?.toString()?.toBooleanStrictOrNull()
            ?: true

        if (key.isEmpty() || command.isEmpty()) {
            cfgWarn("忽略缺少 key 或 command 的自定义命令配置: $values")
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
