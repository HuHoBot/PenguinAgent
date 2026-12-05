package agent

import agent.ai.AgentConfig
import agent.ai.AgentContextConfig
import agent.ai.AgentThinkVisibility
import agent.addon.InstalledAddonStore
import agent.events.commands.CustomCommandRegistry
import agent.events.commands.SensitiveAuditResult
import agent.events.commands.SensitiveFilter
import agent.provider.*
import agent.state.CommandRepositories
import agent.update.UpdateChecker
import agent.web.QrAuthState
import agent.web.WebUiServer
import com.alibaba.fastjson.JSONObject
import io.github.kloping.qqbot.api.v2.GroupMessageEvent
import io.github.kloping.qqbot.entities.ex.Keyboard
import io.github.kloping.qqbot.utils.LoggerImpl
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.util.concurrent.CompletableFuture

/**
 * 所有服务器端实现共享的 HuHoBot 基类接口。
 *
 * 平台端只需实现日志、配置、调度、广播和 [createCommandExecutor] 等原语；
 * 配置状态、自定义命令解析及敏感词审核由这里统一提供。
 */
interface HuHoBot : LoggerProvider, ConfigProvider, CommandProvider, SchedulerProvider, MessageProvider {

    /** QQ 开放平台 AppID；留空时公共运行时不会启动 QQ 客户端。 */
    fun getBotAppId(): String

    /** QQ 开放平台 Secret；留空时公共运行时不会启动 QQ 客户端。 */
    fun getBotSecret(): String

    /** 创建当前服务端平台的原生命令执行器。 */
    fun createCommandExecutor(): HExecution

    /** 重读当前适配器配置，并刷新公共运行时配置。 */
    fun reloadPluginConfig()

    /** 查询指定群内 OpenID 已认证的 QQ 号；未认证时返回 null。 */
    fun getAuthenticatedQq(groupOpenId: String, openId: String): String? = null

    /** 群 OpenID 不在配置中时自动收录（Spigot 侧写回 config.yml）；返回是否新增成功。 */
    fun addGroupOpenId(groupOpenId: String): Boolean = false

    /**
     * 把下载到的附属插件写入服务端插件目录。
     *
     * 只写文件不做热加载，需要重启服务器才会生效。
     *
     * @return 是否写入成功
     */
    fun installAddon(fileName: String, bytes: ByteArray): Boolean = false

    /**
     * 删除已下载的附属插件文件。
     *
     * @return 是否删除成功
     */
    fun removeAddon(fileName: String): Boolean = false

    /** 向配置中的所有 QQ 群发送普通文本。 */
    override fun sendText(text: String) {
        QClient.sendTextToGroups(text, "发送文本")
    }

    /** 向配置中的所有 QQ 群发送自定义 Markdown。 */
    override fun sendMarkdown(markdownContent: String, keyboard: Keyboard?) {
        QClient.sendMarkdown(markdownContent, keyboard)
    }

    /** 向指定 QQ 群发送自定义 Markdown。 */
    override fun sendMarkdownToGroup(
        groupOpenId: String,
        markdownContent: String,
        keyboard: Keyboard?
    ): String? = QClient.sendMarkdownToGroup(groupOpenId, markdownContent, keyboard)

    /** 回复触发消息所在的 QQ 群，发送普通文本。 */
    override fun replyText(event: GroupMessageEvent, text: String): Boolean =
        QClient.replyText(event, text)

    /** 回复触发消息所在的 QQ 群，发送自定义 Markdown。 */
    override fun replyMarkdown(
        event: GroupMessageEvent,
        markdownContent: String,
        keyboard: Keyboard?
    ): Boolean = QClient.replyMarkdown(event, markdownContent, keyboard)

    /** 回复带按钮的帮助消息：不自动撤回，保证按钮长期可点。 */
    fun replyMarkdownPersistent(
        event: GroupMessageEvent,
        markdownContent: String,
        keyboard: Keyboard
    ): Boolean = QClient.replyMarkdownPersistent(event, markdownContent, keyboard)

    /** 回复触发消息所在的 QQ 群，同时发送文本和网络图片。 */
    override fun replyWithImg(
        event: GroupMessageEvent,
        text: String,
        imgUrl: String
    ): Boolean = QClient.replyWithImg(event, text, imgUrl)

    /**
     * QQ SDK 的按日日志文件格式。
     * 默认放到当前客户端配置目录的 logs 下，仍允许平台覆盖或返回 null 禁用文件日志。
     */
    fun getQqBotLogFilePattern(): String? =
        getDataDirectory()?.resolve("logs/Bot-%s.log")?.path

    /**
     * 平台启动时调用：注册平台实例、初始化公共状态并异步启动 QQ 客户端。
     */
    fun initializeRuntime() {
        BotShared.setInstance(this)
        val logger = this
        LoggerImpl.setLogSink(object : LoggerImpl.LogSink {
            override fun log(message: String, level: Int) {
                // SDK 的连接日志会带机器人昵称/AppID，公开日志中一律不落。
                if (message.contains("connected!") || message.contains("Bot(")) return
                when (level) {
                    LoggerImpl.LogSink.ERROR_LEVEL -> logger.log_error("QQ SDK: ${LogSafety.clean(message)}")
                    LoggerImpl.LogSink.DEBUG_LEVEL -> logger.log_debug("QQ SDK: ${LogSafety.clean(message)}")
                    // Normal SDK traffic, including message bodies, stays in data/logs/Bot-*.log;
                    // it is intentionally not copied into the Minecraft server console/log.
                    else -> Unit
                }
            }
        })
        agent.state.DataLayout.migrate(getConfigFile()?.parentFile) { log_info(it) }
        agent.messages.Messages.initialize(getLanguage())
        CommandRepositories.initialize(getDataDirectory()) { log_info(it) }
        InstalledAddonStore.load()
        reloadRuntimeConfig()
        // WebUI 先启动：未配置机器人凭据时也要能打开管理页面完成扫码授权。
        WebUiServer.start()
        agent.remote.RemoteManagement.start(this)
        launchQqClient()
        // OTA 检查失败不应阻止插件启动（部分运行时缺少 add-opens 时反射类加载受限）
        runCatching { UpdateChecker.checkOnStartup(this) }
            .onFailure { log_warning("OTA 检查跳过: " + (it.message ?: it.javaClass.simpleName)) }
    }

    /** 平台停止时调用，释放 SDK 日志桥接和公共运行时资源。 */
    fun shutdownRuntime() {
        try {
            UpdateChecker.shutdown()
            agent.ai.AgentManager.cancelAllSessions()
            cancelQrAuth()
            QClient.shutdown()
        } finally {
            agent.remote.RemoteManagement.stop()
            WebUiServer.stop()
            LoggerImpl.clearLogSink()
        }
    }

    /** 配置重载后调用，使公共自定义命令表立即更新。 */
    fun reloadRuntimeConfig() {
        initializeMarkdownTemplates()
        CustomCommandRegistry.replace(getCustomCommands())
        QClient.syncGroupPanels()
    }

    /** 创建 Markdown 目录，并补充不存在的内置模板；不会覆盖用户已经编辑的文件。 */
    fun initializeMarkdownTemplates() {
        val configDirectory = getDataDirectory()?.absoluteFile
        if (configDirectory == null) {
            log_warning("无法确定插件配置目录，未初始化 Markdown 模板")
            return
        }

        val markdownDirectory = configDirectory.resolve("Markdown")
        if (!markdownDirectory.isDirectory && !markdownDirectory.mkdirs()) {
            log_warning("无法创建 Markdown 目录: ${markdownDirectory.path}")
            return
        }

        DEFAULT_MARKDOWN_TEMPLATES.forEach { (fileName, resourcePath) ->
            val target = markdownDirectory.resolve(fileName)
            if (target.exists()) return@forEach

            val resource = HuHoBot::class.java.classLoader.getResourceAsStream(resourcePath)
            if (resource == null) {
                log_warning("找不到内置 Markdown 模板资源: $resourcePath")
                return@forEach
            }

            try {
                resource.use { Files.copy(it, target.toPath()) }
                log_info("已初始化 Markdown 模板: ${target.path}")
            } catch (_: FileAlreadyExistsException) {
                // 另一个初始化流程已经创建了文件，保留现有内容。
            } catch (error: Exception) {
                log_warning("初始化 Markdown 模板 ${target.path} 失败: ${error.message}")
            }
        }
    }


    /** 把 ai.yml params 的字符串配置转成数值请求参数；全空返回 null。 */
    private fun buildRequestParams(vararg values: String?): com.alibaba.fastjson.JSONObject? {
        val obj = com.alibaba.fastjson.JSONObject()
        val keys = listOf("temperature", "top_p", "frequency_penalty", "presence_penalty")
        for ((index, value) in values.withIndex()) {
            val v = value?.toDoubleOrNull() ?: continue
            obj.put(keys[index], v)
        }
        return if (obj.isEmpty()) null else obj
    }
    /** 启动跨服务端桥（bridge.port>0 且 token 非空时）。 */
    fun startBridgeServer() {
        val p = getBridgePort()
        if (p > 0) {
            val allow = getBridgeAllowCommands()
            val runner: ((String) -> String)? = if (allow) { cmd ->
                runCatching {
                    dispatchCommand(cmd).toCompletableFuture().get().getRawString()
                }.getOrElse { "执行异常: " + (it.message ?: it.javaClass.simpleName) }
            } else null
            agent.bridge.BridgeServer.start(p, getBridgeToken(), runner, allow)
        }
    }

    fun stopBridgeServer() = agent.bridge.BridgeServer.stop()

    /** 使用当前平台的命令执行器执行原生命令。 */
    /** 群连续投递失败后自动移出 bot.groups；平台实现负责落盘与热重载。 */
    fun removeGroupOpenId(openId: String): Boolean = false

    override fun dispatchCommand(command: String): CompletableFuture<HExecution> =
        createCommandExecutor().execute(command.removePrefix("/"))

    /** 组装 AI Agent 配置；未启用或缺少接口地址/密钥时返回 null。 */
    fun getAgentConfig(): AgentConfig? {
        val baseUrl = getAgentBaseUrl()
        val apiKey = getAgentApiKey()
        if (baseUrl.isNullOrBlank() || apiKey.isNullOrBlank()) return null
        return AgentConfig(
            enabled = getAgentEnabled(),
            baseUrl = baseUrl,
            apiKey = apiKey,
            model = getAgentModel()?.takeIf(String::isNotBlank) ?: "gpt-4o-mini",
            commandMode = getAgentCommandMode(),
            think = getAgentThink(),
            thinkLevel = getAgentThinkLevel(),
            thinkParam = getAgentThinkParam(),
            thinkVisibility = AgentThinkVisibility.from(getAgentThinkVisibility()) ?: AgentThinkVisibility.LOG,
            thinkGuide = getAgentThinkGuide(),
            thinkGuidePrompt = getAgentThinkGuidePrompt(),
            context = AgentContextConfig(
                compressTarget = getAgentCompressTarget(),
                compressKeep = getAgentCompressKeep(),
                compressPrompt = getAgentCompressPrompt(),
                truncateDrop = getAgentTruncateDrop()
            ),
            maxTokens = getAgentMaxTokens().takeIf { it > 0 },
            timeoutSeconds = getAgentTimeoutSeconds().coerceIn(30, 600),
            maxSteps = getAgentMaxSteps().coerceIn(1, 100),
            maxWaitSeconds = getAgentMaxWaitSeconds().coerceIn(1, 86_400),
            systemPrompt = getAgentSystemPrompt(),
            allowedTools = getAgentTools(),
            searchProvider = getAgentSearchProvider(),
            extraApiKeys = getAgentApiKeys(),
            fallbackModels = getAgentFallbackModels(),
            backupBaseUrl = getAgentBackupBaseUrl(),
            backupApiKeys = getAgentBackupKeys(),
            backupModel = getAgentBackupModel(),
            requestParams = buildRequestParams(
                getAgentParam("agent.params.temperature"), getAgentParam("agent.params.top-p"),
                getAgentParam("agent.params.frequency-penalty"), getAgentParam("agent.params.presence-penalty")),
            memoryGraphEnabled = getAgentMemoryGraphEnabled(),
            memoryGraphBank = getAgentMemoryBank(),
            memoryGraphInject = getAgentMemoryGraphInject(),
            searchApiUrl = getAgentSearchApiUrl(),
            searchApiKey = getAgentSearchApiKey(),
            searchFetchPages = getSearchFetchPages(),
            searchJsCode = getSearchJsCode(),
            extraHeaders = getAgentExtraHeaders()
        )
    }

    // ---------------------------------------------------------------- WebUI 配置桥接

    /**
     * WebUI 读取当前配置（嵌套 Map，键与 config.yml 的层级一致）。
     * 由各平台实现；未实现时返回空 Map。
     */
    fun getWebUiConfigValues(): Map<String, Any?> = emptyMap()

    /** Optional read-only, platform-specific management data. Never called on the network thread to mutate player state. */
    fun remoteManagementOperation(operation: String, arguments: JSONObject): JSONObject? = null

    /** WebUI 读取指定群的可覆盖配置（与全局结构一致，返回生效值）。未实现时返回空 Map。 */
    fun getWebUiGroupConfigValues(groupId: String): Map<String, Any?> = emptyMap()

    /**
     * WebUI 保存配置：应用扁平 dotted-path 变更并持久化 + 重载。
     * 由各平台实现；未实现时返回 false。
     */
    fun applyWebUiConfigChanges(changes: JSONObject): Boolean = false

    /** Revision and local authorisation are checked again at the actual commit boundary. */
    fun applyManagedWebUiConfigChanges(changes: JSONObject,revision: String,guard: () -> Boolean): Boolean =
        agent.remote.RemoteOperations.revision(this)==revision && guard() && applyWebUiConfigChanges(changes)


    /** WebUI 保存指定群的覆盖配置。未实现时返回 false。 */
    fun applyWebUiGroupConfigChanges(groupId: String, changes: JSONObject): Boolean = false

    /** 删除指定群的覆盖配置，恢复使用全局设置。 */
    fun resetWebUiGroupConfig(groupId: String): Boolean = false

    // ---------------------------------------------------------------- WebUI 扫码授权

    /**
     * WebUI 扫码授权：读取当前授权任务状态快照。
     * 由各平台实现；未实现时返回 [QrAuthState.UNSUPPORTED]。
     */
    fun getQrAuthState(): QrAuthState = QrAuthState.UNSUPPORTED

    /**
     * WebUI 扫码授权：开启一次授权任务；已有进行中的任务时复用同一个任务
     * （控制台与网页共用）。由各平台实现；未实现时返回 false。
     */
    fun startQrAuth(): Boolean = false

    /** WebUI 扫码授权：取消进行中的授权任务。由各平台实现。 */
    fun cancelQrAuth(): Boolean = false

    /** 异步启动 QQ 客户端，避免阻塞各服务端平台的主线程。 */
    fun launchQqClient() {
        val appId = getBotAppId()
        val secret = getBotSecret()
        if (appId.isBlank() || secret.isBlank()) {
            log_warning("未配置 bot.app-id 或 bot.secret，QQ 机器人未启动")
            return
        }

        submitAsync {
            try {
                QClient.launchClient(appId, secret, getQqBotLogFilePattern())
            } catch (error: Exception) {
                log_error("QQ 机器人启动失败: ${error.message}")
            }
        }
    }

    /**
     * 统一命令入口。
     *
     * 普通服务器命令直接交给平台；`huhobot run/adminrun` 会先解析
     * `custom-commands`，完成权限和占位符替换后再交给平台执行。
     */
    fun sendCommand(command: String): CompletableFuture<HExecution> {
        val resolved = CustomCommandRegistry.resolve(command)
        if (resolved.error != null) {
            return CompletableFuture.completedFuture(TextExecution(resolved.error, this))
        }
        return dispatchCommand(applyPlaceholders(null, resolved.command!!))
    }

    /** 统一执行正则过滤、本地敏感词首检和可选 AI 二审。 */
    fun audit(text: String): SensitiveAuditResult = SensitiveFilter.inspect(
        value = filterText(text),
        allowNone = isModerationAllowNone(),
        baseUrl = getAuditBaseUrl(),
        apiKey = getAuditApiKey(),
        model = getAuditModel(),
        words = getSensitiveWords(),
        aiReview = isModerationAiReviewEnabled()
    )

    fun auditText(text: String): String = audit(text).sanitized

    /** WebUI 服务端口；默认 5678。 */
    fun getWebUiPort(): Int = 5678

    /** WebUI 绑定地址；默认 127.0.0.1，需要局域网访问时显式改为 0.0.0.0。 */
    fun getWebUiBindAddress(): String = "127.0.0.1"

    override fun getSearchFetchPages(): Boolean = false
    override fun getSearchJsCode(): String = ""

    fun getOnlineList(): List<String>

    /** 获取指定在线玩家的背包内容（文本格式）；玩家离线返回 null。 */
    fun getPlayerInventory(playerName: String): String? = null

    /** 「我的绑定」个人卡片图；未启用或无绑定返回 null。 */
    fun getBindingCardImage(qqUserId: String): ByteArray? = null

    /** 「玩家信息」大卡片图（战斗/在线时长/盔甲渲染）；平台未实现或无记录返回 null。 */
    fun getPlayerInfoCardImage(playerName: String): ByteArray? = null


    /** 获取指定在线玩家的背包 PNG 图片字节数组；玩家离线或渲染失败返回 null。 */
    fun getPlayerInventoryImage(playerName: String): ByteArray? = null

    /** 获取指定在线玩家的末影箱 PNG 图片字节数组；玩家离线或渲染失败返回 null。 */
    fun getPlayerEnderChestImage(playerName: String): ByteArray? = null

    /** Render one original inventory slot (0-40) or ender slot (0-26). */
    fun getPlayerInventoryItemImage(playerName: String, slot: Int, enderChest: Boolean = false, innerSlot: Int = -1): ByteArray? = null
    fun getPlayerInventoryItemInfo(playerName: String, slot: Int, enderChest: Boolean = false, innerSlot: Int = -1): String? = null
}

private val DEFAULT_MARKDOWN_TEMPLATES = mapOf(
    "online.md" to "Markdown/online.md",
    "motd.md" to "Markdown/motd.md"
)

private class TextExecution(
    private val text: String,
    private val bot: HuHoBot
) : HExecution {
    override fun getRawString(): String = text
    override fun execute(command: String): CompletableFuture<HExecution> = bot.sendCommand(command)
}
