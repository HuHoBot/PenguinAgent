package agent.adapter.config;

import agent.provider.AdminMode;
import agent.provider.ChatFormat;
import agent.provider.CustomCommandDetail;
import agent.provider.Motd;
import agent.provider.PlayerEventFormat;
import agent.provider.WhiteList;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Java implementation behind the adapter's Kotlin-compatible YamlConfig facade. */
public final class YamlConfigCore {
    private final File file;
    private final int defaultPort;
    private final Consumer<String> logger;
    private volatile Map<String, Object> values = Collections.emptyMap();

    public YamlConfigCore(File file, int defaultPort, Consumer<String> logger) {
        this.file = file;
        this.defaultPort = defaultPort;
        this.logger = logger;
    }

    public void initialize(Supplier<? extends InputStream> defaultConfig) throws IOException {
        if (!file.exists()) {
            File parent = file.getParentFile();
            if (parent != null) parent.mkdirs();
            InputStream input = defaultConfig.get();
            if (input == null) throw new IllegalStateException("找不到默认配置资源 config.yml");
            try (InputStream source = input; OutputStream output = new FileOutputStream(file)) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = source.read(buffer)) != -1) output.write(buffer, 0, read);
            }
        }
        reload();
    }

    /** Publish one fully parsed snapshot; a failed reload leaves the previous values intact. */
    public synchronized void reload() throws IOException {
        if (file.length() > 2L * 1024 * 1024) {
            throw new IllegalArgumentException("配置文件超过 2 MiB");
        }
        LoaderOptions options = new LoaderOptions();
        options.setCodePointLimit(2 * 1024 * 1024);
        options.setMaxAliasesForCollections(50);
        options.setNestingDepthLimit(64);
        // A user-editable configuration must not instantiate arbitrary Java classes via YAML tags.
        Yaml yaml = new Yaml(new SafeConstructor(options));
        Object loaded;
        try (InputStream input = new FileInputStream(file)) {
            loaded = yaml.load(input);
        }
        values = loaded instanceof Map ? normalizeMap((Map<?, ?>) loaded) : Collections.emptyMap();
    }

    public String botAppId() { return string("bot.app-id", ""); }
    public String botSecret() { return string("bot.secret", ""); }
    public String botName() { return string("bot.name", "HuHoBot"); }
    public String serverName() { return string("serverName", botName()); }
    public List<String> groupOpenIds() { return stringList("bot.groups"); }
    public boolean suppressQqBotConsoleOutput() { return bool("bot.suppress-console-output", true); }

    public boolean redisEnabled() { return bool("redis.enabled", false); }
    public String redisHost() { return string("redis.host", "localhost"); }
    public int redisPort() { return integer("redis.port", 6379); }
    public String redisPassword() { return nonEmpty(string("redis.password", "")); }
    public String redisChannel() { return string("redis.channel", "HuHoBotChannel"); }

    public ChatFormat chatFormat() {
        return new ChatFormat(
            string("chat-format.from-game", "[游戏] {message}"),
            string("chat-format.from-group", "[QQ] {name}: {message}"),
            bool("chat-format.post-chat", true),
            string("chat-format.start-with", ""),
            true
        );
    }

    public PlayerEventFormat playerEventFormat() {
        return new PlayerEventFormat(
            bool("player-events.join.enabled", true),
            string("player-events.join.format", "[游戏] {name} 加入了服务器"),
            bool("player-events.quit.enabled", true),
            string("player-events.quit.format", "[游戏] {name} 离开了服务器"),
            false, false, "[游戏] {name} {message}", false
        );
    }

    public Map<String, String> markdownFiles() {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("queryOnline", "online.md");
        Object markdown = node("markdown");
        if (markdown instanceof Map) {
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) markdown).entrySet()) {
                String name = trimmed(entry.getKey());
                if (!name.isEmpty() && entry.getValue() != null) {
                    files.put(name, entry.getValue().toString());
                }
            }
        }
        return files;
    }

    public Motd motd() {
        return new Motd(
            string("motd.server-ip", "127.0.0.1"), integer("motd.server-port", defaultPort),
            string("motd.api", ""), string("motd.text", ""),
            bool("motd.post-img", false), bool("motd.use-markdown", false)
        );
    }

    public WhiteList whiteList() {
        return new WhiteList(
            string("whitelist.add-command", "whitelist add {name}"),
            string("whitelist.del-command", "whitelist remove {name}")
        );
    }

    public List<String> filterRegexList() { return stringList("filter-regex"); }
    public AdminMode adminMode() {
        AdminMode mode = AdminMode.Companion.from(string("admin.mode", "both"));
        return mode == null ? AdminMode.BOTH : mode;
    }
    public List<String> adminOpenIds() { return stringList("admin.openids"); }
    public boolean fullForwardingByDefault() { return bool("features.full-amount", false); }

    public Map<String, Boolean> commandSwitches() {
        Object commands = node("commands");
        if (!(commands instanceof Map)) return Collections.emptyMap();
        Map<String, Boolean> switches = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : ((Map<?, ?>) commands).entrySet()) {
            Object value = entry.getValue();
            Boolean parsed = value instanceof Boolean ? (Boolean) value : strictBoolean(String.valueOf(value));
            switches.put(String.valueOf(entry.getKey()), parsed == null ? true : parsed);
        }
        return switches;
    }

    public String auditBaseUrl() { return nonEmpty(string("audit.base-url", "")); }
    public String auditApiKey() { return nonEmpty(string("audit.api-key", "")); }
    public String auditModel() { return nonEmpty(string("audit.model", "")); }

    public List<CustomCommandDetail> customCommands() {
        Object commands = node("custom-commands");
        if (!(commands instanceof List)) return Collections.emptyList();
        List<CustomCommandDetail> result = new ArrayList<>();
        for (Object item : (List<?>) commands) {
            if (!(item instanceof Map)) continue;
            Map<?, ?> command = (Map<?, ?>) item;
            String key = trimmed(command.get("key"));
            String invocation = trimmed(command.get("command"));
            Integer permission = parseInteger(command.get("permission"));
            if (isBlank(key) || isBlank(invocation)) {
                logger.accept("忽略缺少 key 或 command 的自定义命令配置: " + command);
            } else {
                result.add(new CustomCommandDetail(key, invocation, permission == null ? 0 : permission, true));
            }
        }
        return result;
    }

    private String string(String path, String fallback) {
        Object value = node(path);
        return value == null ? fallback : value.toString();
    }

    private boolean bool(String path, boolean fallback) {
        Object value = node(path);
        if (value instanceof Boolean) return (Boolean) value;
        if (value instanceof Number) return ((Number) value).intValue() != 0;
        if (value instanceof String) {
            Boolean parsed = strictBoolean((String) value);
            return parsed == null ? fallback : parsed;
        }
        return fallback;
    }

    private int integer(String path, int fallback) {
        Object value = node(path);
        if (value instanceof Number) return ((Number) value).intValue();
        if (value instanceof String) {
            Integer parsed = parseInteger(value);
            return parsed == null ? fallback : parsed;
        }
        return fallback;
    }

    private List<String> stringList(String path) {
        Object value = node(path);
        if (!(value instanceof Iterable)) return Collections.emptyList();
        List<String> result = new ArrayList<>();
        for (Object item : (Iterable<?>) value) if (item != null) result.add(item.toString());
        return result;
    }

    private Object node(String path) {
        Object current = values;
        for (String part : path.split("\\.")) {
            if (!(current instanceof Map)) return null;
            current = ((Map<?, ?>) current).get(part);
            if (current == null) return null;
        }
        return current;
    }

    private static Map<String, Object> normalizeMap(Map<?, ?> source) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : source.entrySet()) {
            Object value = entry.getValue();
            if (value instanceof Map) {
                value = normalizeMap((Map<?, ?>) value);
            } else if (value instanceof List) {
                List<Object> items = new ArrayList<>();
                for (Object item : (List<?>) value) {
                    items.add(item instanceof Map ? normalizeMap((Map<?, ?>) item) : item);
                }
                value = items;
            }
            result.put(String.valueOf(entry.getKey()), value);
        }
        return result;
    }

    private static String nonEmpty(String value) { return value.isEmpty() ? null : value; }
    private static String trimmed(Object value) {
        if (value == null) return "";
        String text = value.toString();
        int start = 0;
        int end = text.length();
        while (start < end) {
            int codePoint = text.codePointAt(start);
            if (!isWhitespace(codePoint)) break;
            start += Character.charCount(codePoint);
        }
        while (end > start) {
            int codePoint = text.codePointBefore(end);
            if (!isWhitespace(codePoint)) break;
            end -= Character.charCount(codePoint);
        }
        return text.substring(start, end);
    }
    private static Boolean strictBoolean(String value) {
        if ("true".equals(value)) return true;
        if ("false".equals(value)) return false;
        return null;
    }
    private static Integer parseInteger(Object value) {
        if (value == null) return null;
        try { return Integer.valueOf(value.toString()); }
        catch (NumberFormatException ignored) { return null; }
    }
    private static boolean isBlank(String value) {
        for (int index = 0; index < value.length();) {
            int codePoint = value.codePointAt(index);
            if (!isWhitespace(codePoint)) return false;
            index += Character.charCount(codePoint);
        }
        return true;
    }
    private static boolean isWhitespace(int codePoint) {
        return Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint);
    }
}
