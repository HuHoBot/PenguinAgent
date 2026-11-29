package agent.proxy.commands

import agent.proxy.HuHoBotProxy
import agent.web.WebPanelClient
import org.yaml.snakeyaml.Yaml
import java.nio.charset.StandardCharsets

/**
 * Velocity / BungeeCord 共用的 WebPanel 子命令实现。
 *
 * `send` 由平台端提供，负责把消息切回主线程发给命令发送者。
 */
internal object WebPanelCommands {
    private val TOKEN_RE = Regex("^[a-z0-9]{10}$")

    fun webpanel(plugin: HuHoBotProxy, send: (String) -> Unit) {
        send("正在上传 config.yml 并生成 WebPanel 链接…")
        plugin.submitAsync {
            val message = try {
                val file = plugin.getConfigFile()
                    ?: throw IllegalStateException("找不到 config.yml，请先启动一次代理生成默认配置")
                if (!file.isFile) throw IllegalStateException("找不到 config.yml，请先启动一次代理生成默认配置")
                val result = WebPanelClient.upload(file, file.readText(StandardCharsets.UTF_8), file.name)
                "WebPanel 链接: ${result.url}\n在网页上修改并保存后，执行 ${result.command} 即可应用到代理。"
            } catch (error: Exception) {
                "生成 WebPanel 失败：${error.message}"
            }
            send(message)
        }
    }

    fun apply(plugin: HuHoBotProxy, token: String, send: (String) -> Unit) {
        if (!TOKEN_RE.matches(token)) {
            send("用法: /huhobot config <面板ID>")
            return
        }
        val file = plugin.getConfigFile()
        if (file == null || !file.isFile) {
            send("找不到 config.yml，无法应用 WebPanel 配置。")
            return
        }
        send("正在从 WebPanel 拉取配置并重载…")
        plugin.submitAsync {
            val message = try {
                val text = WebPanelClient.fetchConfig(file, token)
                // 先用 SnakeYAML 校验，坏文件绝不覆盖现有配置。
                val parsed = Yaml().load<Any?>(text)
                require(parsed is Map<*, *> && parsed.containsKey("bot")) { "配置缺少 bot 段，已拒绝覆盖" }
                if (!WebPanelClient.writeConfig(file, text)) throw IllegalStateException("写入 config.yml 失败")
                plugin.submit { plugin.reloadPluginConfig() }
                "已应用 WebPanel 配置，代理正在重载。"
            } catch (error: Exception) {
                "应用 WebPanel 配置失败：${error.message}"
            }
            send(message)
        }
    }
}
