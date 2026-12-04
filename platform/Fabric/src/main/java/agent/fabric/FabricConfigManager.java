package agent.fabric;

import agent.provider.AdminMode;
import agent.provider.ChatFormat;
import agent.provider.Motd;
import agent.provider.PlayerEventFormat;
import agent.provider.WhiteList;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Fabric 配置管理：config.yml 与 Spigot 版同构。
 * 轻量 YAML 解析（任意层级嵌套 + 数组），无第三方依赖。
 */
public final class FabricConfigManager {
    private final HuHoBotFabricMod mod;
    private final File configFile;
    private Map<String, String> props = Map.of();

    public FabricConfigManager(HuHoBotFabricMod mod) {
        this.mod = mod;
        File dataDir = mod.getDataDirectory();
        this.configFile = new File(dataDir, "config.yml");
    }

    public File getConfigFile() { return configFile; }

    public void initialize() {
        reload();
    }

    public void reload() {
        try {
            if (!configFile.exists()) {
                configFile.getParentFile().mkdirs();
                try (var in = mod.getClass().getClassLoader().getResourceAsStream("config.yml");
                     var out = Files.newOutputStream(configFile.toPath())) {
                    if (in != null) in.transferTo(out);
                }
                mod.log_info("已生成默认配置: " + configFile + "（请填写 bot.app-id / bot.secret）");
            }
            props = parseYaml(configFile);
        } catch (IOException e) {
            mod.log_warning("配置读取失败: " + e.getMessage());
        }
    }

    private String get(String key, String def) { return props.getOrDefault(key, def); }
    private boolean getBool(String key, boolean def) {
        String v = props.get(key);
        return v == null ? def : v.equalsIgnoreCase("true");
    }
    private int getInt(String key, int def) {
        String v = props.get(key);
        return v == null ? def : parseIntSafe(v, def);
    }
    private static int parseIntSafe(String s, int def) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return def; }
    }
    private java.util.List<String> getList(String key) {
        String v = props.get(key);
        return v == null ? java.util.List.of() : java.util.Arrays.stream(v.split(",")).map(String::trim).filter(x -> !x.isEmpty()).collect(java.util.stream.Collectors.toList());
    }

    public String botAppId() { return get("bot.app-id", ""); }
    public String botSecret() { return get("bot.secret", ""); }
    public String botName() { return get("bot.name", "HuHoBot"); }
    public int webUiPort() { return getInt("webui-port", 5678); }
    public String webUiBindAddress() { return get("webui-bind-address", "127.0.0.1"); }
    public java.util.List<String> groupOpenIds() { return getList("bot.groups"); }

    public ChatFormat chatFormat() {
        return new ChatFormat(
            get("chat-format.from-game", "[游戏] {name}: {message}"),
            get("chat-format.from-group", "[QQ] {name}: {message}"),
            getBool("chat-format.post-chat", true),
            get("chat-format.start-with", ""),
            getBool("chat-format.strip-colour-codes", true));
    }

    public PlayerEventFormat playerEventFormat() {
        return new PlayerEventFormat(
            getBool("player-events.join.enabled", true),
            get("player-events.join.format", "[游戏] {name} 加入了服务器"),
            getBool("player-events.quit.enabled", true),
            get("player-events.quit.format", "[游戏] {name} 离开了服务器"),
            getBool("player-events.always-forward", false),
            getBool("player-events.death.enabled", true),
            get("player-events.death.format", "[游戏] {name} {message}"),
            getBool("player-events.death.use-plugin-message", false));
    }

    public Motd motd() {
        return new Motd(
            get("motd.server-ip", "127.0.0.1"),
            getInt("motd.server-port", 25565),
            get("motd.api", "https://motd.minebbs.com/api/status?ip={ip}&stype=auto"),
            get("motd.text", ""),
            getBool("motd.post-img", true),
            getBool("motd.use-markdown", true));
    }

    public WhiteList whiteList() {
        return new WhiteList(
            get("binding.whitelist.add-command", "whitelist add {name}"),
            get("binding.whitelist.remove-command", "whitelist remove {name}"));
    }

    public java.util.List<String> filterRegexList() { return getList("filter-regex"); }
    public AdminMode adminMode() { return AdminMode.Companion.from(get("admin.mode", "both")) == null ? AdminMode.BOTH : AdminMode.Companion.from(get("admin.mode", "both")); }
    public java.util.List<String> adminOpenIds() { return getList("admin.openids"); }

    /** 极简 YAML 解析（任意层级嵌套 + 数组）。 */
    public static Map<String, String> parseYaml(File file) throws IOException {
        Map<String, String> out = new LinkedHashMap<>();
        if (!file.exists()) return out;
        record Level(int indent, String prefix) {}
        var stack = new java.util.ArrayDeque<Level>();
        stack.push(new Level(-1, ""));
        for (String raw : Files.readAllLines(file.toPath())) {
            String noComment = raw.contains("#") ? raw.substring(0, raw.indexOf('#')) : raw;
            if (noComment.isBlank()) continue;
            int indent = noComment.length() - noComment.stripLeading().length();
            String trimmed = noComment.trim();
            if (trimmed.startsWith("- ")) continue;
            int idx = trimmed.indexOf(':');
            if (idx <= 0) continue;
            while (stack.size() > 1 && stack.peek().indent() >= indent) stack.pop();
            String parentPrefix = stack.peek().prefix();
            String key = trimmed.substring(0, idx).trim();
            String value = trimmed.substring(idx + 1).trim();
            if (value.isEmpty()) {
                stack.push(new Level(indent, parentPrefix + key + "."));
                continue;
            }
            if (value.length() >= 2 && ((value.startsWith("'") && value.endsWith("'")) || (value.startsWith("\"") && value.endsWith("\"")))) {
                value = value.substring(1, value.length() - 1);
            }
            out.put(parentPrefix + key, value);
        }
        return out;
    }
}
