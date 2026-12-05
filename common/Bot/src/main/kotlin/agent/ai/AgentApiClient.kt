package agent.ai

import com.alibaba.fastjson.JSON
import com.alibaba.fastjson.JSONArray
import com.alibaba.fastjson.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** 接口返回的 token 用量；接口不返回 usage 时为 null。 */
class AgentTokenUsage(
    /** 请求侧消耗的 token 数（上下文体积） */
    val promptTokens: Int,
    /** 回复侧消耗的 token 数 */
    val completionTokens: Int,
    val totalTokens: Int
)

/** OpenAI Chat Completions 兼容接口返回的一次对话结果。 */
class AgentChatResult(
    /** 模型返回的正文；无正文时可能为 null。引导模式下的思考块已从这里剥离。 */
    val content: String?,
    /** 模型返回的推理思考过程（仅推理模型提供，如 reasoning_content / reasoning）；不支持推理时为 null */
    val reasoning: String?,
    /** 模型要求的工具调用列表；没有工具调用时为 null */
    val toolCalls: JSONArray?,
    /** 本次调用的 token 用量 */
    val usage: AgentTokenUsage? = null
)

/** 调用 AI 接口失败（网络、鉴权、超时、模型不支持 function calling 等）。 */
class AgentApiException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/**
 * 面向 OpenAI 兼容接口的 Chat Completions 客户端，支持 tools(function calling)。
 *
 * 仅依赖项目已有的 fastjson 与 JDK 原生 HTTP 连接，与 [agent.events.commands.SensitiveFilter]
 * 保持一致的实现风格。
 */
class AgentApiClient(
    baseUrl: String,
    apiKey: String,
    model: String,
    /** 思考程度档位；留空表示不附加任何思考参数 */
    private val thinkLevel: String = "",
    /** 思考参数名，按模型厂商选择 */
    private val thinkParam: String = "",
    /** 请求的 max_tokens 上限；null 表示不在请求体中出现（保持服务端默认）。 */
    private val maxTokens: Int? = null,
    /** 请求的读超时（秒）。 */
    private val timeoutSeconds: Int = 120,
    private val extraHeaders: Map<String, String> = emptyMap(),
    /**
     * 接入点链（密钥池 / 降级模型 / 备用 API）；为空时按单个 baseUrl/apiKey/model 构造。
     * 每次失败按 [AiEndpointChain] 的顺序换下一个尝试，全部失败抛最后一次异常。
     */
    chain: AiEndpointChain? = null,
    /** 额外请求参数（temperature/top_p/frequency_penalty/presence_penalty 与自定义键值）；null/空 = 用默认。 */
    private val requestParams: com.alibaba.fastjson.JSONObject? = null) {

    private val endpoints: AiEndpointChain = chain ?: AiEndpointChain.single(baseUrl, apiKey, model)

    /** 诊断用：最近一次成功请求使用的 endpoint 描述。 */
    @Volatile
    var lastEndpoint: String? = null
        private set

    /**
     * 最近一次调用里"思考参数没能生效"的提示，由 [AgentManager] 取走记日志。
     *
     * 档位和参数名对不上时（例如把 token 预算填给只认字符串档位的参数），
     * 这里不能让请求直接失败，但也不能悄悄吞掉，由调用方写进日志方便排查。
     */
    @Volatile
    var thinkingWarning: String? = null
        private set

    /** 诊断用：最近一次响应的原始 content（剥离思考块之前）。 */
    @Volatile
    var lastRawContent: String? = null
        private set

    /**
     * 调用 chat/completions，返回模型正文、推理思考与工具调用。
     *
     * @param tools 工具定义；传 null 表示不带工具（上下文压缩这类纯文本任务用）
     */
    fun chat(messages: List<JSONObject>, tools: JSONArray?): AgentChatResult {
        thinkingWarning = null
        val attempts = endpoints.attempts()
        if (attempts.isEmpty()) throw AgentApiException("AI 接口配置不完整：缺少可用的接入点（base-url/api-key/model）")
        var lastError: AgentApiException? = null
        for ((index, attempt) in attempts.withIndex()) {
            val (attemptBaseUrl, attemptKey, attemptModel) = attempt
            val body = JSONObject().apply {
                put("model", attemptModel)
                put("messages", messages)
                if (tools != null) put("tools", tools)
                // 采样参数：ai.yml params 配置了就用配置值，否则默认 0.3
                put("temperature", requestParams?.getDouble("temperature") ?: 0.3)
                requestParams?.getDouble("top_p")?.let { put("top_p", it) }
                requestParams?.getDouble("frequency_penalty")?.let { put("frequency_penalty", it) }
                requestParams?.getDouble("presence_penalty")?.let { put("presence_penalty", it) }
                requestParams?.getJSONObject("custom")?.forEach { (k, v) -> put(k, v) }
                if (maxTokens != null && maxTokens > 0) put("max_tokens", maxTokens)
            }
            if (thinkLevel.isNotBlank() && thinkParam.isNotBlank()) {
                thinkingWarning = AgentThinking.applyRequest(body, thinkLevel, thinkParam)
            }
            try {
                val result = buildResult(attemptBaseUrl, attemptKey, body)
                lastEndpoint = "$attemptBaseUrl · $attemptModel"
                return result
            } catch (error: AgentApiException) {
                lastError = error
                // 还有候选（密钥/降级模型/备用 API）就继续，全部失败再抛最后一次的错误
                if (index == attempts.lastIndex) throw error
            }
        }
        throw lastError ?: AgentApiException("AI 接口调用失败：无可用尝试")
    }

    /** 发送请求并解析响应。 */
    private fun buildResult(baseUrl: String, apiKey: String, body: JSONObject): AgentChatResult {
        val responseText = post(baseUrl, apiKey, body.toJSONString())

        val response = JSON.parseObject(responseText)
        val choices = response.getJSONArray("choices")
            ?: throw AgentApiException("AI 接口响应缺少 choices 字段: ${responseText.take(500)}")
        val message = choices.getJSONObject(0)?.getJSONObject("message")
            ?: throw AgentApiException("AI 接口响应缺少 message 字段: ${responseText.take(500)}")

        // 引导模式下模型把分析写在 [思考] 标签里，这里当作思考过程剥出来，正文只留答复
        lastRawContent = message.getString("content")
        val (thinkBlocks, visible) = AgentThinking.splitThinkBlocks(message.getString("content"))
        val reasoning = listOfNotNull(extractReasoning(message), thinkBlocks)
            .filter { it.isNotBlank() }
            .joinToString("\n\n")
            .takeIf { it.isNotBlank() }

        return AgentChatResult(
            content = visible.takeIf { it.isNotBlank() },
            reasoning = reasoning,
            toolCalls = message.getJSONArray("tool_calls"),
            usage = extractUsage(response)
        )
    }

    /** 解析 usage 字段，用于按真实 token 数做上下文压缩。 */
    private fun extractUsage(response: JSONObject): AgentTokenUsage? {
        val usage = response.getJSONObject("usage") ?: return null
        val prompt = usage.getInteger("prompt_tokens") ?: return null
        val completion = usage.getInteger("completion_tokens") ?: 0
        return AgentTokenUsage(prompt, completion, usage.getInteger("total_tokens") ?: prompt + completion)
    }

    /** 从响应 message 中提取推理模型的思考内容，不支持推理时返回 null。 */
    private fun extractReasoning(message: JSONObject): String? {
        val reasoningContent = message.get("reasoning_content")
        if (reasoningContent is String && reasoningContent.isNotBlank()) return reasoningContent
        val reasoning = message.get("reasoning") ?: return null
        return when (reasoning) {
            is String -> reasoning.takeIf { it.isNotBlank() }
            is JSONArray -> reasoning.joinToString("\n") { element ->
                if (element is JSONObject) element.getString("content") ?: element.toJSONString()
                else element.toString()
            }.takeIf { it.isNotBlank() }
            is JSONObject -> reasoning.getString("content")?.takeIf { it.isNotBlank() }
                ?: reasoning.toJSONString()
            else -> reasoning.toString()
        }
    }

    private fun post(baseUrl: String, apiKey: String, json: String): String {
        val url = baseUrl.trimEnd('/') + "/chat/completions"
        val timeoutMillis = timeoutSeconds.coerceIn(30, 600) * 1000
        val connection = try {
            (URL(url).openConnection(ProxySupport.currentProxy()) as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 15_000
                readTimeout = timeoutMillis
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Authorization", "Bearer $apiKey")
                extraHeaders.forEach { (k, v) -> runCatching { setRequestProperty(k, v) } }
            }
        } catch (error: Exception) {
            throw AgentApiException("无法连接 AI 接口 $url: ${error.message}", error)
        }

        try {
            connection.outputStream.use { it.write(json.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val errorBody = connection.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            if (code !in 200..299) {
                throw AgentApiException("AI 接口返回 HTTP $code: ${errorBody?.take(500).orEmpty()}")
            }
            return connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (error: AgentApiException) {
            throw error
        } catch (error: Exception) {
            throw AgentApiException("请求 AI 接口失败: ${error.message}", error)
        } finally {
            try {
                connection.disconnect()
            } catch (_: Exception) {
            }
        }
    }
}
