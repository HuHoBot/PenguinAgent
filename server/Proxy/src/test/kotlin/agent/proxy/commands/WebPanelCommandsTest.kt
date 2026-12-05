package agent.proxy.commands

import agent.proxy.HuHoBotProxy
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class WebPanelCommandsTest {
    @Test fun validatesTheExpectedWebPanelConfigurationShape() {
        WebPanelCommands.validateConfigYaml("bot:\n  groups: [g]\n")
        assertFailsWith<IllegalArgumentException> {
            WebPanelCommands.validateConfigYaml("serverName: Test\n")
        }
        assertFailsWith<IllegalArgumentException> {
            WebPanelCommands.validateConfigYaml("bot: null\n".repeat(220_000))
        }
    }

    @Test fun untrustedYamlObjectTagsCannotInstantiateJavaClasses() {
        assertFailsWith<Exception> {
            WebPanelCommands.validateConfigYaml("bot: !!java.net.URL 'https://example.invalid/'\n")
        }
    }

    @Test fun invalidTokenAndMissingConfigReturnBeforeSchedulingDownloads() {
        val messages = mutableListOf<String>()
        val plugin = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(HuHoBotProxy::class.java)) {
            _, method, _ -> if (method.name == "getConfigFile") null else error("unexpected ${method.name}")
        } as HuHoBotProxy
        WebPanelCommands.apply(plugin, "WRONG") { messages += it }
        WebPanelCommands.apply(plugin, "abc123def4") { messages += it }
        assertEquals(listOf("用法: /huhobot config <面板ID>", "找不到 config.yml，无法应用 WebPanel 配置。"), messages)
    }
}
