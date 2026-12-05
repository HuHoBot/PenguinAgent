package agent.ai

/**
 * AI 接入点与尝试顺序（密钥池 / 模型降级 / 备用 API）。
 *
 * 约定（与配置注释保持一致）：
 * - 同一接入点内：模型优先降级（每个模型先轮完所有密钥），再切换密钥；
 * - 所有备用 API 排在主接入点之后；
 * - 全部尝试失败时抛最后一次的异常，由调用方按原逻辑处理。
 */
data class AiEndpoint(
    val baseUrl: String,
    /** 密钥池：按顺序尝试。 */
    val keys: List<String>,
    /** 模型列表：第一个为主模型，其余为降级模型。 */
    val models: List<String>
) {
    fun attempts(): List<Pair<String, String>> =
        models.flatMap { model -> keys.map { key -> model to key } }
}

class AiEndpointChain(val endpoints: List<AiEndpoint>) {

    /** 全部尝试顺序：(baseUrl, apiKey, model)。 */
    fun attempts(): List<Triple<String, String, String>> =
        endpoints.flatMap { endpoint ->
            endpoint.attempts().map { (model, key) -> Triple(endpoint.baseUrl, key, model) }
        }

    val size: Int get() = attempts().size

    companion object {
        /** 单接入点单密钥单模型（兼容旧配置）。 */
        fun single(baseUrl: String, apiKey: String, model: String): AiEndpointChain =
            AiEndpointChain(listOf(AiEndpoint(baseUrl, listOfNotNull(apiKey.takeIf(String::isNotBlank)), listOf(model))))

        fun of(vararg endpoints: AiEndpoint) = AiEndpointChain(endpoints.toList())
    }
}

/**
 * Agent / 聊天 AI 的访问门控：黑名单优先，白名单为空表示不限制。
 * @param ids 待校验的身份集合（如 sender openid、group_openid），命中任一即按该身份判定。
 */
object AiAccess {
    /** 白/黑名单均容忍 null（旧平台实现或测试桩可能返回 null，等同未配置）。 */
    fun allow(whitelist: Collection<String>?, blacklist: Collection<String>?, vararg ids: String): Boolean {
        val clean = { values: Collection<String>? -> values.orEmpty().map { it.trim() }.filter { it.isNotEmpty() }.toSet() }
        val denied = clean(blacklist)
        if (ids.any { it in denied }) return false
        val allowed = clean(whitelist)
        if (allowed.isEmpty()) return true
        return ids.any { it in allowed }
    }
}
