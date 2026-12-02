package agent.ai

import kotlin.test.*

class AiEndpointChainTest {

    @Test
    fun attemptsOrderIsModelsOuterKeysInnerBackupLast() {
        val chain = AiEndpointChain.of(
            AiEndpoint("https://primary.example", listOf("keyA", "keyB"), listOf("m1", "m2")),
            AiEndpoint("https://backup.example", listOf("keyC"), listOf("m3"))
        )
        val attempts = chain.attempts()
        assertEquals(
            listOf(
                Triple("https://primary.example", "keyA", "m1"),
                Triple("https://primary.example", "keyB", "m1"),
                Triple("https://primary.example", "keyA", "m2"),
                Triple("https://primary.example", "keyB", "m2"),
                Triple("https://backup.example", "keyC", "m3")
            ),
            attempts,
            "模型优先降级，每个模型先轮完密钥；备用 API 最后"
        )
    }

    @Test
    fun singleBuildsExactlyOneAttemptAndToleratesBlankKey() {
        assertEquals(1, AiEndpointChain.single("https://a.example", "k", "m").attempts().size)
        assertEquals(0, AiEndpointChain.single("https://a.example", "", "m").attempts().size)
    }

    @Test
    fun agentConfigChainDeduplicatesAndBackupInheritsWhenBlank() {
        val config = AgentConfig(
            enabled = true, baseUrl = "https://main.example", apiKey = "primary-key", model = "m-main",
            commandMode = AgentCommandMode.MANUAL, think = false, thinkLevel = "", thinkParam = "",
            thinkVisibility = AgentThinkVisibility.LOG, thinkGuide = false, thinkGuidePrompt = "",
            context = AgentContextConfig(4000, 20, "", 10),
            extraApiKeys = listOf("primary-key", "key2", " "),
            fallbackModels = listOf("m-fallback", "m-main"),
            backupBaseUrl = "https://backup.example",
            backupApiKeys = emptyList(), backupModel = null
        )
        assertEquals(
            listOf(
                Triple("https://main.example", "primary-key", "m-main"),
                Triple("https://main.example", "key2", "m-main"),
                Triple("https://main.example", "primary-key", "m-fallback"),
                Triple("https://main.example", "key2", "m-fallback"),
                Triple("https://backup.example", "primary-key", "m-main"),
                Triple("https://backup.example", "key2", "m-main"),
                Triple("https://backup.example", "primary-key", "m-fallback"),
                Triple("https://backup.example", "key2", "m-fallback")
            ),
            config.endpointChain().attempts(),
            "主密钥去重、降级模型去重；备用 API 未填 keys/model 时完整沿用主接入点的密钥池与模型列表"
        )
    }

    @Test
    fun accessGatePrefersBlacklistAndEmptyWhitelistAllowsAll() {
        assertTrue(AiAccess.allow(emptyList(), emptyList(), "user-1", "group-1"))
        assertTrue(AiAccess.allow(null, null, "user-1"), "null 名单等同未配置")
        assertFalse(AiAccess.allow(listOf("user-1"), listOf("group-1"), "user-1", "group-1"), "黑名单优先")
        assertFalse(AiAccess.allow(listOf("user-2"), emptyList(), "user-1"), "白名单非空时名单外拒绝")
        assertTrue(AiAccess.allow(listOf("user-1"), emptyList(), "user-1", "group-9"))
        assertTrue(AiAccess.allow(listOf(" user-1 "), listOf(" user-3 "), "user-1"), "名单项首尾空白被忽略")
    }
}
