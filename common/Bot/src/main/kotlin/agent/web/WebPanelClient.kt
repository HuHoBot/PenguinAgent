package agent.web

import com.alibaba.fastjson.JSON
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * 中心化 WebPanel（Cloudflare Workers）的通用客户端。
 *
 * 所有平台共用：上传 config.yml 换面板链接、按 ID 拉回保存后的配置、把配置原子写回本地文件。
 * 网络调用必须放在调用方的异步线程里，别阻塞游戏/代理主线程。
 */
object WebPanelClient {
    const val DEFAULT_BASE_URL = "https://webpanel.huhobot.dpdns.org/"

    private const val TIMEOUT_MS = 20_000
    private const val MAX_RESPONSE_BYTES = 4 * 1024 * 1024
    private val TOKEN_RE = Regex("^[a-z0-9]{10}$")

    data class UploadResult(val token: String, val url: String, val command: String)

    /** 从配置文件里读 webpanel.base-url；留空/非法时回退默认值，统一补尾斜杠。 */
    fun baseUrl(configFile: File?): String {
        val raw = readBaseUrl(configFile)
        val value = raw?.trim().takeUnless { it.isNullOrEmpty() } ?: DEFAULT_BASE_URL
        return if (value.endsWith("/")) value else "$value/"
    }

    private fun readBaseUrl(configFile: File?): String? {
        val file = configFile?.takeIf(File::isFile) ?: return null
        val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return null
        var inSection = false
        for (line in text.lineSequence()) {
            if (!line.startsWith(" ") && !line.startsWith("\t")) {
                inSection = line.substringBefore(':').trim() == "webpanel"
                continue
            }
            if (inSection) {
                val trimmed = line.trim()
                if (trimmed.startsWith("base-url:")) {
                    return trimmed.substringAfter(':').trim().trim('\'', '"')
                }
            }
        }
        return null
    }

    fun upload(configFile: File?, content: String, filename: String): UploadResult =
        upload(baseUrl(configFile), content, filename)

    fun upload(base: String, content: String, filename: String): UploadResult {
        val payload = JSON.parseObject("{}")
        payload["content"] = content
        payload["filename"] = filename.ifBlank { "config.yml" }
        val body = request("POST", base + "api/upload", payload.toJSONString())
        val obj = runCatching { JSON.parseObject(body) }
            .getOrElse { throw IllegalStateException("WebPanel 返回了无法识别的响应") }
        val token = obj.getString("token")?.trim().orEmpty()
        if (!TOKEN_RE.matches(token)) throw IllegalStateException("WebPanel 返回的面板 ID 无效")
        val url = obj.getString("url")?.takeIf(String::isNotBlank) ?: (base + token)
        return UploadResult(token, url, "hb config $token")
    }

    fun fetchConfig(configFile: File?, token: String): String = fetchConfig(baseUrl(configFile), token)

    fun fetchConfig(base: String, token: String): String {
        if (!TOKEN_RE.matches(token)) throw IllegalStateException("面板 ID 应为 10 位小写字母或数字")
        return request("GET", base + "api/config/" + token, null)
    }

    /** 原子替换配置文件；调用方负责先校验 YAML 是否合法。 */
    fun writeConfig(configFile: File, text: String): Boolean {
        if (text.length > MAX_RESPONSE_BYTES) return false
        val temp = File(configFile.parentFile, configFile.name + ".webpanel.tmp")
        return try {
            temp.writeText(text, StandardCharsets.UTF_8)
            Files.move(temp.toPath(), configFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            true
        } catch (_: Exception) {
            runCatching { temp.delete() }
            false
        }
    }

    private fun request(method: String, url: String, jsonBody: String?): String {
        val uri = try {
            URI.create(url)
        } catch (error: Exception) {
            throw IllegalStateException("WebPanel Base URL 无效：${error.message}")
        }
        if (uri.scheme?.lowercase() !in setOf("http", "https")) {
            throw IllegalStateException("WebPanel Base URL 必须使用 http 或 https")
        }
        val connection = uri.toURL().openConnection() as HttpURLConnection
        connection.requestMethod = method
        connection.connectTimeout = TIMEOUT_MS
        connection.readTimeout = TIMEOUT_MS
        connection.useCaches = false
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("User-Agent", "HuHoBot-Penguin-WebPanel/1.0")

        try {
            if (jsonBody != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                val bytes = jsonBody.toByteArray(StandardCharsets.UTF_8)
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
            }

            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.use(::readLimited).orEmpty()

            if (code !in 200..299) {
                val reason = runCatching { JSON.parseObject(text).getString("error") }.getOrNull()
                throw IllegalStateException(reason?.takeIf(String::isNotBlank) ?: "WebPanel 请求失败（HTTP $code）")
            }
            if (text.isBlank()) throw IllegalStateException("WebPanel 返回了空响应")
            return text
        } catch (error: SocketTimeoutException) {
            throw IllegalStateException("连接 WebPanel 超时，请检查网络或 Base URL")
        } catch (error: IOException) {
            throw IllegalStateException("连接 WebPanel 失败：${error.message}")
        } finally {
            connection.disconnect()
        }
    }

    private fun readLimited(input: java.io.InputStream): String {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            if (total > MAX_RESPONSE_BYTES) throw IllegalStateException("WebPanel 响应过大（超过 4 MB）")
            out.write(buffer, 0, count)
        }
        return out.toString(StandardCharsets.UTF_8.name())
    }
}
