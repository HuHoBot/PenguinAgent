package agent.proxy.commands;

import agent.proxy.HuHoBotProxy;
import agent.web.WebPanelClient;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;
import java.util.regex.Pattern;
import kotlin.Unit;
import kotlin.jvm.functions.Function1;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/** Shared non-blocking WebPanel commands for the Bungee and Velocity proxy entrypoints. */
public final class WebPanelCommands {
    private static final Pattern TOKEN = Pattern.compile("[a-z0-9]{10}");

    private WebPanelCommands() { }

    public static void webpanel(HuHoBotProxy plugin, Function1<? super String, Unit> send) {
        send.invoke("正在上传 config.yml 并生成 WebPanel 链接…");
        plugin.submitAsync(() -> {
            String message;
            try {
                File file = plugin.getConfigFile();
                if (file == null || !file.isFile()) {
                    throw new IllegalStateException("找不到 config.yml，请先启动一次代理生成默认配置");
                }
                String content = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
                WebPanelClient.UploadResult result = WebPanelClient.INSTANCE.upload(file, content, file.getName());
                message = "WebPanel 链接: " + result.getUrl() + "\n在网页上修改并保存后，执行 "
                    + result.getCommand() + " 即可应用到代理。";
            } catch (Exception error) {
                message = "生成 WebPanel 失败：" + error.getMessage();
            }
            send.invoke(message);
        });
    }

    public static void apply(HuHoBotProxy plugin, String token, Function1<? super String, Unit> send) {
        if (!TOKEN.matcher(token).matches()) {
            send.invoke("用法: /huhobot config <面板ID>");
            return;
        }
        File file = plugin.getConfigFile();
        if (file == null || !file.isFile()) {
            send.invoke("找不到 config.yml，无法应用 WebPanel 配置。");
            return;
        }
        send.invoke("正在从 WebPanel 拉取配置并重载…");
        plugin.submitAsync(() -> {
            String message;
            try {
                String text = WebPanelClient.INSTANCE.fetchConfig(file, token);
                validateConfigYaml(text);
                if (!WebPanelClient.INSTANCE.writeConfig(file, text)) {
                    throw new IllegalStateException("写入 config.yml 失败");
                }
                plugin.submit(() -> plugin.reloadPluginConfig());
                message = "已应用 WebPanel 配置，代理正在重载。";
            } catch (Exception error) {
                message = "应用 WebPanel 配置失败：" + error.getMessage();
            }
            send.invoke(message);
        });
    }

    /** Reject object tags and parser bombs before replacing an existing configuration. */
    static void validateConfigYaml(String text) {
        if (text.length() > 2 * 1024 * 1024) {
            throw new IllegalArgumentException("配置文件超过 2 MiB");
        }
        LoaderOptions options = new LoaderOptions();
        options.setCodePointLimit(2 * 1024 * 1024);
        options.setMaxAliasesForCollections(50);
        options.setNestingDepthLimit(64);
        Object parsed = new Yaml(new SafeConstructor(options)).load(text);
        if (!(parsed instanceof Map) || !((Map<?, ?>) parsed).containsKey("bot")) {
            throw new IllegalArgumentException("配置缺少 bot 段，已拒绝覆盖");
        }
    }
}
