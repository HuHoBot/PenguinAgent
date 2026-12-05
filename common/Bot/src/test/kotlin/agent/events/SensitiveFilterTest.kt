package agent.events

import agent.events.commands.SensitiveFilter
import com.alibaba.fastjson.JSON
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

class SensitiveFilterTest {
    @Test fun emptyCustomListStillUsesBuiltInRulesAndDoesNotBlockCleanText() {
        val blocked = SensitiveFilter.inspect("这句话包含傻 逼", words = emptyList(), aiReview = false)
        assertTrue(blocked.blocked)
        assertTrue(blocked.matchedWords.contains("傻逼"))
        assertNotEquals(blocked.original, blocked.sanitized)
        val clean = SensitiveFilter.inspect("正常的服务器聊天", words = emptyList(), aiReview = false)
        assertFalse(clean.blocked)
        assertEquals(clean.original, clean.sanitized)
    }

    @Test fun customWordsAreNormalisedAndAllowNoneIsExplicit() {
        assertTrue(SensitiveFilter.inspect("请不要发 S E C R E T", listOf("secret"), aiReview = false).blocked)
        assertFalse(SensitiveFilter.inspect("傻 逼 secret", listOf("secret"), allowNone = true, aiReview = false).matchedWords.contains("傻逼"))
        assertTrue(SensitiveFilter.inspect("傻 逼 secret", listOf("secret"), allowNone = true, aiReview = false).blocked)
        assertFalse(SensitiveFilter.inspect("傻 逼", emptyList(), allowNone = true, aiReview = false).blocked)
    }

    @Test fun aiReviewCanOnlyAddAConfirmedViolationAndMalformedResponsesFailOpenToLocalRules() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/chat/completions") { exchange ->
            exchange.requestBody.close()
            val response = JSON.toJSONString(mapOf("choices" to listOf(mapOf("message" to mapOf("content" to "{\"violation\":true,\"reason\":\"fixture\"}")))))
                .toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, response.size.toLong())
            exchange.responseBody.use { it.write(response) }
        }
        server.start()
        try {
            val result = SensitiveFilter.inspect(
                "没有本地词但需要AI拦截", words = emptyList(),
                baseUrl = "http://127.0.0.1:${server.address.port}/v1", apiKey = "fixture",
                model = "fixture", aiReview = true
            )
            assertTrue(result.blocked)
            assertTrue(result.aiBlocked)
            assertTrue(result.sanitized.contains("拦截"))
        } finally { server.stop(0) }
    }

    @Test fun normalizationBlocksFullWidthAndInvisibleSeparatorBypasses() {
        val separated = SensitiveFilter.inspect("不要发色\u200B-情", aiReview = false)
        assertTrue(separated.blocked)
        assertTrue(separated.matchedWords.contains("色情"))
        assertEquals("【内容已拦截】", separated.sanitized)
        val fullWidth = SensitiveFilter.inspect("ＳＥＣＲＥＴ", words = listOf("secret"), allowNone = true, aiReview = false)
        assertEquals("【内容已拦截】", fullWidth.sanitized)
        assertEquals("*secret*", SensitiveFilter.maskForAi("secret", listOf("secret"), true).first)
    }

    @Test fun aiReviewRequiresBooleanTrueAndFailsOpenOnHttpErrorsAndOverlongInput() {
        val contents = listOf(
            200 to "{\"violation\":\"true\"}",
            200 to "{\"violation\":1}",
            200 to "not-json",
            500 to "{\"violation\":true}",
            200 to "{\"violation\":true,\"reason\":\"fixture\"}"
        )
        val sent = CopyOnWriteArrayList<com.alibaba.fastjson.JSONObject>()
        val authorization = CopyOnWriteArrayList<String>()
        val calls = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/chat/completions") { exchange ->
            val request = exchange.requestBody.bufferedReader(Charsets.UTF_8).use { JSON.parseObject(it.readText()) }
            sent.add(request)
            authorization.add(exchange.requestHeaders.getFirst("Authorization"))
            val (status, content) = contents[calls.getAndIncrement()]
            val response = JSON.toJSONString(mapOf("choices" to listOf(mapOf("message" to mapOf("content" to content)))))
                .toByteArray(Charsets.UTF_8)
            exchange.sendResponseHeaders(status, response.size.toLong())
            exchange.responseBody.use { it.write(response) }
        }
        server.start()
        try {
            val url = "http://127.0.0.1:${server.address.port}/v1/"
            repeat(4) {
                assertFalse(SensitiveFilter.inspect("普通消息", baseUrl = url, apiKey = "fixture", aiReview = true).blocked)
            }
            val confirmed = SensitiveFilter.inspect("普通消息", baseUrl = url, apiKey = "fixture", aiReview = true)
            assertTrue(confirmed.aiBlocked)
            assertEquals("fixture", confirmed.aiReason)
            assertFalse(SensitiveFilter.inspect("x".repeat(2049), baseUrl = url, apiKey = "fixture", aiReview = true).blocked)
            assertEquals(contents.size, calls.get())
            assertTrue(authorization.all { it == "Bearer fixture" })
            assertTrue(sent.all { it.getInteger("max_tokens") == 80 && it.getJSONArray("messages")?.size == 2 })
        } finally { server.stop(0) }
    }

    @Test fun unavailableAiServiceFailsOpenToLocalRules() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port
        server.start()
        server.stop(0)
        val result = SensitiveFilter.inspect("普通消息", baseUrl = "http://127.0.0.1:$port/v1", apiKey = "fixture", aiReview = true)
        assertFalse(result.blocked)
        assertEquals("普通消息", result.sanitized)
    }
}
