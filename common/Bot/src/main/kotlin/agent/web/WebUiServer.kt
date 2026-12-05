package agent.web

import agent.HuHoBot
import agent.QClient
import agent.addon.AddonCenterClient
import agent.addon.InstalledAddonStore
import agent.provider.BotShared
import agent.state.GroupDirectory
import com.alibaba.fastjson.JSON
import com.alibaba.fastjson.JSONObject
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * HuHoBot WebUI 管理服务器。
 *
 * 在 5678 端口提供：
 *  - 暗色简约风格的图形化配置界面
 *  - 登录鉴权（令牌），密码由 [WebUiPassword] 管理
 *  - 配置读取 / 保存 / 重载 / 修改 WebUI 密码
 *
 * 启动流程见 [start]，关闭见 [stop]。
 */
object WebUiServer {

    private const val DEFAULT_PORT = 5678
    private const val TOKEN_TTL_MILLIS = 24 * 60 * 60 * 1000L

    private var httpServer: HttpServer? = null
    private val running = AtomicBoolean(false)

    /**
     * 处理请求的线程池。
     *
     * HttpServer.stop() 只停监听，不会关闭外部传进来的 executor，
     * 所以这里必须自己持有引用，在 [stop] 里显式关闭，否则每次插件重载都会漏 2 个线程。
     */
    private var executor: ExecutorService? = null

    /** token -> 过期时间戳 */
    private val tokens = ConcurrentHashMap<String, Long>()

    /** 启动 WebUI 服务器；已在运行时直接返回。 */
    @Synchronized
    fun start() {
        if (running.get()) return
        try {
            val plugin = BotShared.getPlugin()
            val port = plugin.getWebUiPort()
            val bindAddress = plugin.getWebUiBindAddress().trim().ifEmpty { "127.0.0.1" }
            val server = HttpServer.create(InetSocketAddress(bindAddress, port), 0)
            val pool = Executors.newFixedThreadPool(2)
            server.executor = pool
            executor = pool
            server.createContext("/", WebUiServer::handle)
            server.start()
            httpServer = server
            running.set(true)
            plugin.log_info("网页配置UI已在$bindAddress:${port}启动" + if (bindAddress == "127.0.0.1") "" else "（已绑定非回环地址，请注意安全风险）")
            val generated = WebUiPassword.ensureGenerated()
            if (generated.isNotEmpty()) {
                plugin.log_info("WebUI 管理密码（仅首次启动自动生成，可用 ${plugin.getGameCommandPath("huhobot")} password 修改）: $generated")
            } else {
                plugin.log_info("WebUI 管理密码: 已设置（可用 ${plugin.getGameCommandPath("huhobot")} password 修改）")
            }
        } catch (error: Exception) {
            // 启动失败时把已经建好的线程池一并收掉，避免泄漏
            executor?.shutdownNow()
            executor = null
            BotShared.getPlugin().log_warning("WebUI 启动失败（端口可能被占用）: ${error.message}")
        }
    }

    /** 停止 WebUI 服务器。 */
    @Synchronized
    fun stop() {
        if (!running.get()) return
        try {
            httpServer?.stop(0)
        } catch (_: Exception) {
        }
        httpServer = null
        // HttpServer.stop() 不会关闭外部传入的 executor，必须显式关闭
        executor?.shutdownNow()
        executor = null
        running.set(false)
        tokens.clear()
    }

    /** 游戏内 /hb password 修改密码后，清除已登录的旧令牌。 */
    fun invalidateAllTokens() {
        tokens.clear()
    }

    private fun handle(exchange: HttpExchange) {
        exchange.responseHeaders.set("X-Content-Type-Options","nosniff")
        exchange.responseHeaders.set("X-Frame-Options","DENY")
        exchange.responseHeaders.set("Referrer-Policy","no-referrer")
        exchange.responseHeaders.set("Content-Security-Policy","default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data: https:; font-src 'self' data:; media-src 'self' data:; connect-src 'self'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'")
        try {
            val path = exchange.requestURI.path
            val method = exchange.requestMethod

            when {
                path == "/" || path == "/index.html" -> serveResource(exchange, "/webui/index.html", "text/html; charset=utf-8")
                path == "/app.js" -> serveResource(exchange, "/webui/app.js", "application/javascript; charset=utf-8")
                path == "/style.css" -> serveResource(exchange, "/webui/style.css", "text/css; charset=utf-8")
                path == "/manage" && method == "GET" -> serveResource(exchange, "/management/index.html", "text/html; charset=utf-8")
                path == "/management/app.js" && method == "GET" -> serveResource(exchange, "/management/app.js", "application/javascript; charset=utf-8")
                path == "/management/style.css" && method == "GET" -> serveResource(exchange, "/management/style.css", "text/css; charset=utf-8")
                path == "/management/env-bg.png" && method == "GET" -> serveResource(exchange, "/assets/internal/env-bg.png", "image/png")
                path == "/api/management/state" && method == "GET" -> handleManagementState(exchange)
                path == "/api/management/rpc" && method == "POST" -> handleManagementRpc(exchange)
                path == "/api/login" && method == "POST" -> handleLogin(exchange)
                path == "/api/config" && method == "GET" -> handleGetConfig(exchange)
                path == "/api/config" && method == "POST" -> handleSaveConfig(exchange)
                path == "/api/group-config/reset" && method == "POST" -> handleResetGroupConfig(exchange)
                path == "/api/group-panel/rebuild" && method == "POST" -> handleRebuildGroupPanel(exchange)
                path == "/api/status" && method == "GET" -> handleStatus(exchange)
                path == "/api/qr/status" && method == "GET" -> handleQrStatus(exchange)
                path == "/api/qr/start" && method == "POST" -> handleQrStart(exchange)
                path == "/api/qr/cancel" && method == "POST" -> handleQrCancel(exchange)
                path == "/api/addons" && method == "GET" -> handleAddonList(exchange)
                path == "/api/addons/install" && method == "POST" -> handleAddonInstall(exchange)
                path == "/api/addons/remove" && method == "POST" -> handleAddonRemove(exchange)
                path == "/api/password" && method == "POST" -> handlePassword(exchange)
                // TTS 音频缓存：QQ 服务器拉取语音的公网入口（无需鉴权；文件名严格校验）
                path.startsWith("/tts-cache/") -> serveTtsCache(exchange, path.removePrefix("/tts-cache/"))
                else -> respond(exchange, 404, """{"error":"Not Found"}""")
            }
        } catch (error: agent.remote.RemoteDenied) {
            runCatching {respond(exchange,error.code,JSON.toJSONString(mapOf("error" to error.message)))}
        } catch (error: Throwable) {
            try {
                respond(exchange, 500, JSON.toJSONString(mapOf("error" to (error.message ?: "internal error"))))
            } catch (_: Throwable) {
            }
        } finally {
            exchange.close()
        }
    }

    // ---------------------------------------------------------------- 静态资源

    /**
     * TTS 语音缓存文件服务。仅接受 `tts-<时间戳>-<tag>.<格式>` 形式的文件名
     * （由 TtsManager 生成），防止路径穿越与任意文件读取。
     */
    private fun serveTtsCache(exchange: HttpExchange, fileName: String) {
        if (!fileName.matches(Regex("tts-\\d+-[A-Za-z0-9_]+\\.(wav|mp3|pcm16?)"))) {
            respond(exchange, 404, "Not Found")
            return
        }
        val plugin = agent.provider.BotShared.getPluginOrNull()
        val dir = plugin?.getDataDirectory()?.resolve("tts-cache")
        val file = dir?.resolve(fileName)
        if (file == null || !file.isFile) {
            respond(exchange, 404, "Not Found")
            return
        }
        val bytes = file.readBytes()
        exchange.responseHeaders.set(
            "Content-Type",
            if (fileName.endsWith(".mp3")) "audio/mpeg" else "audio/wav"
        )
        exchange.responseHeaders.set("Cache-Control", "no-store")
        exchange.sendResponseHeaders(200, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    private fun serveResource(exchange: HttpExchange, resourcePath: String, contentType: String) {
        val stream = WebUiServer::class.java.getResourceAsStream(resourcePath)
        if (stream == null) {
            respond(exchange, 404, "Not Found")
            return
        }
        val bytes = stream.use { it.readBytes() }
        exchange.responseHeaders.set("Content-Type", contentType)
        exchange.responseHeaders.set("Cache-Control", "no-store")
        exchange.sendResponseHeaders(200, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    // ---------------------------------------------------------------- API

    private fun handleLogin(exchange: HttpExchange) {
        val body = parseBody(exchange) ?: return respond(exchange, 400, """{"error":"bad request"}""")
        val password = body.getString("password").orEmpty()
        if (!WebUiPassword.verify(password)) {
            respond(exchange, 401, """{"error":"密码错误"}""")
            return
        }
        val token = generateToken()
        tokens[token] = System.currentTimeMillis() + TOKEN_TTL_MILLIS
        respond(exchange, 200, JSON.toJSONString(mapOf("token" to token)))
    }

    private fun handleManagementState(exchange: HttpExchange) {
        if (!authorize(exchange)) return
        val plugin=BotShared.getPlugin()
        val payload=mapOf("ok" to true,"server" to mapOf("name" to plugin.getServerName()),"connected" to true,"platform" to plugin.getPlatform(),"version" to plugin.getPluginVersion(),"capabilities" to agent.remote.RemotePolicy.OPERATIONS,"snapshot" to agent.remote.RemoteOperations.status(plugin),"services" to agent.remote.RemoteManagement.status())
        respond(exchange,200,JSON.toJSONString(payload))
    }

    private fun handleManagementRpc(exchange: HttpExchange) {
        if (!authorize(exchange)) return
        val body=parseBody(exchange)?:return respond(exchange,400,"""{"ok":false,"error":"请求格式不正确"}""")
        val operation=body.getString("operation").orEmpty()
        if(operation=="commands.execute" && !body.getBooleanValue("confirm"))return respond(exchange,400,"""{"ok":false,"error":"执行前需要确认"}""")
        try {
            val data=agent.remote.RemoteOperations.execute(BotShared.getPlugin(),null,operation,body.getJSONObject("arguments")?:JSONObject())
            data.remove("backup")
            respond(exchange,200,JSON.toJSONString(mapOf("ok" to true,"data" to data)))
        } catch(error: agent.remote.RemoteDenied) {
            respond(exchange,error.code,JSON.toJSONString(mapOf("ok" to false,"error" to error.message)))
        } catch(_: Exception) {
            respond(exchange,503,"""{"ok":false,"error":"服务器未确认操作，请查看实际状态"}""")
        }
    }

    private fun handleGetConfig(exchange: HttpExchange) {
        if (!authorize(exchange)) return
        val plugin = BotShared.getPlugin()
        val group = parseQuery(exchange)["group"]?.trim().orEmpty()
        val payload = JSONObject()
        payload["schema"] = JSON.parseArray(WebUiSchema.toJson())
        payload["platform"] = plugin.getPlatform()
        scheduleGroupNameRefresh(plugin)
        payload["groupNames"] = JSON.toJSON(GroupDirectory.snapshot())
        payload["groups"] = JSON.toJSON(plugin.getGroupOpenIdList())
        if (group.isNotEmpty()) {
            payload["scope"] = "group"
            payload["groupId"] = group
            payload["values"] = JSON.toJSON(agent.remote.RemoteOperations.safeValues(plugin.getWebUiGroupConfigValues(group),false))
        } else {
            payload["scope"] = "global"
            payload["values"] = JSON.toJSON(agent.remote.RemoteOperations.safeValues(plugin.getWebUiConfigValues(),false))
        }
        respond(exchange, 200, payload.toJSONString())
    }

    /** 群名称走网络查询，后台刷新，本次先用缓存名称返回。 */
    private fun scheduleGroupNameRefresh(plugin: HuHoBot) {
        val stale = plugin.getGroupOpenIdList().filter { GroupDirectory.isStale(it) }
        if (stale.isEmpty()) return
        plugin.submitAsync { QClient.refreshGroupNames(stale) }
    }

    private fun handleSaveConfig(exchange: HttpExchange) {
        if (!authorize(exchange)) return
        val group = parseQuery(exchange)["group"]?.trim().orEmpty()
        val body = parseBody(exchange) ?: return respond(exchange, 400, """{"error":"bad request"}""")
        val changes = body.getJSONObject("changes") ?: return respond(exchange, 400, """{"error":"changes required"}""")
        changes.entries.removeAll {it.value==agent.remote.RemoteOperations.MASK}
        val applied = if (group.isNotEmpty()) {
            BotShared.getPlugin().applyWebUiGroupConfigChanges(group, changes)
        } else {
            BotShared.getPlugin().applyWebUiConfigChanges(changes)
        }
        if (applied) {
            respond(exchange, 200, """{"ok":true}""")
        } else {
            respond(exchange, 500, """{"error":"配置保存失败"}""")
        }
    }

    private fun handleResetGroupConfig(exchange: HttpExchange) {
        if (!authorize(exchange)) return
        val body = parseBody(exchange) ?: return respond(exchange, 400, """{"error":"bad request"}""")
        val group = body.getString("group")?.trim().orEmpty().ifEmpty {
            parseQuery(exchange)["group"]?.trim().orEmpty()
        }
        if (group.isEmpty()) return respond(exchange, 400, """{"error":"group required"}""")
        val ok = BotShared.getPlugin().resetWebUiGroupConfig(group)
        if (ok) respond(exchange, 200, """{"ok":true}""")
        else respond(exchange, 500, """{"error":"重置群配置失败"}""")
    }

    /** 删掉并重建某个群的 QQ 指令面板；面板在 QQ 端“卡住”不显示时由管理员手动触发。 */
    private fun handleRebuildGroupPanel(exchange: HttpExchange) {
        if (!authorize(exchange)) return
        val body = parseBody(exchange) ?: return respond(exchange, 400, """{"error":"bad request"}""")
        val group = body.getString("group")?.trim().orEmpty()
        if (group.isEmpty()) return respond(exchange, 400, """{"error":"group required"}""")
        val result = QClient.rebuildGroupPanel(group)
        if (result.ok) respond(exchange, 200, JSON.toJSONString(mapOf("ok" to true, "message" to result.message)))
        else respond(exchange, 409, JSON.toJSONString(mapOf("error" to result.message)))
    }

    private fun handleStatus(exchange: HttpExchange) {
        if (!authorize(exchange)) return
        val plugin = BotShared.getPlugin()
        val payload = JSONObject()
        payload["platform"] = plugin.getPlatform()
        payload["version"] = plugin.getPluginVersion()
        payload["serverName"] = plugin.getServerName()
        payload["botName"] = plugin.getBotName()
        payload["appId"] = plugin.getBotAppId()
        payload["qqConnected"] = QClient.getStarter() != null
        payload["online"] = plugin.getOnlineList()
        payload["bridge"] = JSON.toJSON(agent.bridge.BridgeServer.snapshot())
        payload["bridgeCmdResults"] = JSON.toJSON(agent.web.BridgeEvents.snapshot())
        val groupOpenIds = plugin.getGroupOpenIdList()
        scheduleGroupNameRefresh(plugin)
        payload["groups"] = JSON.toJSON(
            groupOpenIds.map { openId ->
                mapOf(
                    "openId" to openId,
                    "name" to (GroupDirectory.nameOf(openId) ?: ""),
                    "suffix" to openId.takeLast(6)
                )
            }
        )
        payload["agentEnabled"] = plugin.getAgentEnabled()
        respond(exchange, 200, payload.toJSONString())
    }

    // ---------------------------------------------------------------- 扫码授权

    /** 读取扫码授权状态；前端每 2 秒轮询一次，本方法只做内存读取不做网络请求。 */
    private fun handleQrStatus(exchange: HttpExchange) {
        if (!authorize(exchange)) return
        val qr = BotShared.getPlugin().getQrAuthState()
        val payload = JSONObject()
        payload["supported"] = qr.supported
        payload["state"] = qr.state
        payload["qrUrl"] = qr.qrUrl
        payload["qrImage"] = qr.qrImageBase64
        payload["message"] = qr.message
        payload["refreshCount"] = qr.refreshCount
        payload["appId"] = qr.appId
        payload["qqConnected"] = QClient.getStarter() != null
        respond(exchange, 200, payload.toJSONString())
    }

    /** 开启（或复用进行中的）扫码授权任务；控制台与网页共用同一次授权任务。 */
    private fun handleQrStart(exchange: HttpExchange) {
        if (!authorize(exchange)) return
        val ok = BotShared.getPlugin().startQrAuth()
        respond(exchange, 200, JSON.toJSONString(mapOf("ok" to ok)))
    }

    /** 取消进行中的扫码授权任务。 */
    private fun handleQrCancel(exchange: HttpExchange) {
        if (!authorize(exchange)) return
        val ok = BotShared.getPlugin().cancelQrAuth()
        respond(exchange, 200, JSON.toJSONString(mapOf("ok" to ok)))
    }

    /** 附属插件中心列表（仅 Spigot / Paper）。 */
    private fun handleAddonList(exchange: HttpExchange) {
        if (!authorize(exchange)) return
        val query = parseQuery(exchange)
        val search = query["search"]
        val addons = AddonCenterClient.listAddons(search)
        val loaded = BotShared.getPlugin().getServerPluginList().toMutableList()
        val installedFiles = InstalledAddonStore.files().toMutableList()
        val records = InstalledAddonStore.all().toMutableList()
        records.forEach { record ->
            if (record.file.isNotBlank() && record.file !in installedFiles) installedFiles.add(record.file)
            if (record.name.isNotBlank() && record.name !in loaded) loaded.add(record.name)
        }

        // 扫描 plugins 目录下的 jar 文件，为已安装但没有本地记录的插件补充合成记录，
        // 让前端能显示删除按钮（手动安装的插件没有 InstalledAddonStore 记录）
        val pluginsDir = BotShared.getPlugin().getConfigFile()?.parentFile?.parentFile
        val jarFiles = pluginsDir?.listFiles { file -> file.extension.equals("jar", true) }?.map { it.name } ?: emptyList()
        val recordNames = records.map { it.name.lowercase() }.toSet()
        val loadedLower = loaded.map { it.lowercase() }.toSet()
        for (entry in addons) {
            val name = entry.name.lowercase()
            if (name in loadedLower && name !in recordNames) {
                val matchedFile = (installedFiles + jarFiles).firstOrNull { file ->
                    file.lowercase().contains(name)
                }
                if (matchedFile != null) {
                    records.add(
                        InstalledAddonStore.Record(
                            id = entry.id,
                            name = entry.name,
                            version = entry.version,
                            file = matchedFile,
                            installedAt = 0L
                        )
                    )
                }
            }
        }
        val payload = JSONObject()
        payload["center"] = AddonCenterClient.CENTER_URL
        payload["total"] = addons.size
        payload["installed"] = JSON.toJSON(loaded)
        payload["installedRecords"] = JSON.toJSON(
            records.map { record ->
                mapOf(
                    "id" to record.id,
                    "name" to record.name,
                    "version" to record.version,
                    "file" to record.file
                )
            }
        )
        payload["plugins"] = JSON.toJSON(
            addons.map { entry ->
                mapOf(
                    "id" to entry.id,
                    "name" to entry.name,
                    "version" to entry.version,
                    "author" to entry.author,
                    "description" to entry.description,
                    "tags" to entry.tags,
                    "serverType" to entry.serverType,
                    "fileName" to entry.jarName,
                    "fileSize" to entry.jarSize,
                    "downloads" to entry.downloads,
                    "readme" to entry.readme.take(4000)
                )
            }
        )
        respond(exchange, 200, payload.toJSONString())
    }

    /** 下载插件到服务端插件目录；不热加载，需重启生效。 */
    private fun handleAddonInstall(exchange: HttpExchange) {
        if (!authorize(exchange)) return
        val body = parseBody(exchange) ?: return respond(exchange, 400, """{"error":"bad request"}""")
        val id = body.getString("id").orEmpty().trim()
        if (id.isEmpty()) return respond(exchange, 400, """{"error":"缺少插件 ID"}""")

        val plugin = BotShared.getPlugin()
        val detail = AddonCenterClient.detail(id)
        val downloaded = AddonCenterClient.download(id)
            ?: return respond(exchange, 502, """{"error":"下载失败，请稍后重试"}""")
        val target = safeFileName(downloaded.fileName, id)
        if (!plugin.installAddon(target, downloaded.bytes)) {
            return respond(exchange, 500, """{"error":"写入插件目录失败"}""")
        }
        InstalledAddonStore.record(
            id = id,
            name = detail?.name.orEmpty(),
            version = detail?.version.orEmpty(),
            file = target
        )
        plugin.log_info("已从附属插件中心下载 $target，重启服务器后生效")
        respond(
            exchange, 200,
            JSON.toJSONString(mapOf("ok" to true, "file" to target, "restart" to true))
        )
    }

    /** 删除已下载的附属插件文件；同样需要重启服务器。 */
    private fun handleAddonRemove(exchange: HttpExchange) {
        if (!authorize(exchange)) return
        val body = parseBody(exchange) ?: return respond(exchange, 400, """{"error":"bad request"}""")
        val file = body.getString("file").orEmpty().trim()
        if (file.isEmpty()) return respond(exchange, 400, """{"error":"缺少文件名"}""")
        val record = InstalledAddonStore.removeByFile(file)
            ?: return respond(exchange, 404, """{"error":"未找到该插件的安装记录"}""")
        val deleted = BotShared.getPlugin().removeAddon(record.file)
        if (!deleted) {
            InstalledAddonStore.record(record.id, record.name, record.version, record.file)
            return respond(exchange, 500, """{"error":"删除文件失败"}""")
        }
        BotShared.getPlugin().log_info("已删除附属插件 ${record.file}，重启服务器后生效")
        respond(exchange, 200, JSON.toJSONString(mapOf("ok" to true, "file" to record.file, "restart" to true)))
    }

    /** 只保留文件名，避免远端返回的路径影响写入位置。 */
    private fun safeFileName(rawName: String, id: String): String {
        val base = rawName.substringAfterLast('/').substringAfterLast('\\').trim()
        val cleaned = base.replace(Regex("[^A-Za-z0-9._\\-\\u4e00-\\u9fa5]"), "_")
        if (cleaned.isBlank() || cleaned.contains("..")) return "addon-$id.jar"
        return if (cleaned.endsWith(".jar", true) || cleaned.endsWith(".zip", true)) cleaned
        else "$cleaned.jar"
    }

    private fun parseQuery(exchange: HttpExchange): Map<String, String> {
        val raw = exchange.requestURI.rawQuery ?: return emptyMap()
        return raw.split("&")
            .mapNotNull { part ->
                if (part.isBlank()) return@mapNotNull null
                val key = part.substringBefore('=')
                val value = part.substringAfter('=', "")
                java.net.URLDecoder.decode(key, "UTF-8") to
                    java.net.URLDecoder.decode(value, "UTF-8")
            }
            .toMap()
    }

    private fun handlePassword(exchange: HttpExchange) {        if (!authorize(exchange)) return
        val body = parseBody(exchange) ?: return respond(exchange, 400, """{"error":"bad request"}""")
        val newPassword = body.getString("newPassword").orEmpty()
        if (WebUiPassword.changePassword(newPassword)) {
            invalidateAllTokens()
            respond(exchange, 200, """{"ok":true}""")
        } else {
            respond(exchange, 400, """{"error":"密码需至少 6 位"}""")
        }
    }

    // ---------------------------------------------------------------- 工具方法

    private fun parseBody(exchange: HttpExchange): JSONObject? {
        val output=java.io.ByteArrayOutputStream()
        exchange.requestBody.use { input ->
            val buffer=ByteArray(8192)
            while(true){val n=input.read(buffer);if(n<0)break;if(output.size()+n>1048576)throw agent.remote.RemoteDenied(413,"提交内容超过安全上限");output.write(buffer,0,n)}
        }
        val bytes=output.toByteArray()
        if (bytes.isEmpty()) return null
        return try {
            JSON.parseObject(String(bytes, Charsets.UTF_8)) ?: JSONObject()
        } catch (_: Exception) {
            JSONObject()
        }
    }

    private fun authorize(exchange: HttpExchange): Boolean {
        val header = exchange.requestHeaders.getFirst("Authorization").orEmpty()
        val token = header.removePrefix("Bearer ").trim()
        if (token.isNotEmpty() && tokens[token]?.let { it > System.currentTimeMillis() } == true) {
            return true
        }
        respond(exchange, 401, """{"error":"未授权"}""")
        return false
    }

    private fun generateToken(): String {
        val sb = StringBuilder(64)
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
        val random = java.security.SecureRandom()
        repeat(64) { sb.append(alphabet[random.nextInt(alphabet.length)]) }
        return sb.toString()
    }

    private fun respond(exchange: HttpExchange, code: Int, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        exchange.responseHeaders.set("Content-Type", "application/json; charset=utf-8")
        exchange.sendResponseHeaders(code, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }
}