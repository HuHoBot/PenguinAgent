package agent.fabric;

import agent.config.AgentConfigReader;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;

/** Fabric 配置管理：继承 AgentConfigReader，与 Spigot 版配置语义完全一致。 */
public final class FabricConfigManager extends AgentConfigReader {
    private final HuHoBotFabricMod mod;
    private final File configFile;
    private Map<String, String> props = Map.of();
    private Map<String, String> aiProps = Map.of();

    public FabricConfigManager(HuHoBotFabricMod mod) {
        this.mod = mod;
        File dataDir = mod.getDataDirectory();
        this.configFile = new File(dataDir, "config.yml");
    }

    public File getConfigFile() { return configFile; }

    public void initialize() { reload(); }

    public void reload() {
        props = parseYaml(ensureResource(configFile, "config.yml"));
        aiProps = parseYaml(ensureResource(new File(mod.getDataDirectory(), "ai.yml"), "ai.yml"));
    }

    private File ensureResource(File file, String resource) {
        try {
            if (!file.exists()) {
                file.getParentFile().mkdirs();
                try (var in = mod.getClass().getClassLoader().getResourceAsStream(resource);
                     var out = Files.newOutputStream(file.toPath())) {
                    if (in != null) in.transferTo(out);
                }
            }
        } catch (IOException ignored) {}
        return file;
    }

    private String get(String key, String def) { return props.getOrDefault(key, def); }
    private boolean getBool(String key, boolean def) {
        String v = props.get(key);
        return v == null ? def : v.equalsIgnoreCase("true");
    }
    private int getInt(String key, int def) { return parseIntSafe(props.get(key), def); }
    private java.util.List<String> getList(String key) {
        String v = props.get(key);
        return v == null ? java.util.List.of() : java.util.Arrays.stream(v.split(",")).map(String::trim).filter(x -> !x.isEmpty()).collect(java.util.stream.Collectors.toList());
    }
    private static int parseIntSafe(String s, int def) { try { return Integer.parseInt(s.trim()); } catch (Exception e) { return def; } }

    /* ── 对外便捷读取 ── */
    public int webUiPort() { try { return getInt("webui-port", 5678); } catch (Exception e) { return 5678; } }
    public String webUiBindAddress() { try { return get("webui-bind-address", "127.0.0.1"); } catch (Exception e) { return "127.0.0.1"; } }

    /* ── AgentConfigReader 基础读取层 ── */

    @Override public String rawStr(String path, String def) { return get(path, def); }
    @Override public boolean rawBool(String path, boolean def) { return getBool(path, def); }
    @Override public int rawInt(String path, int def) { return getInt(path, def); }
    @Override public long rawLong(String path, long def) { String v = props.get(path); try { return v == null ? def : Long.parseLong(v.trim()); } catch (Exception e) { return def; } }
    @Override public double rawDouble(String path, double def) { String v = props.get(path); try { return v == null ? def : Double.parseDouble(v.trim()); } catch (Exception e) { return def; } }
    @Override public java.util.List<String> rawStrList(String path) { return getList(path); }
    @Override public java.util.List<Map<?, ?>> rawMapList(String path) { return java.util.List.of(); }
    @Override public Object rawAny(String path) { return props.get(path); }
    @Override public java.util.List<Object> rawAnyList(String path) { return getList(path).stream().map(x -> (Object) x).collect(java.util.stream.Collectors.toList()); }
    @Override public boolean rawHas(String path, boolean ignoreCase) {
        if (!ignoreCase) return props.containsKey(path);
        for (String k : props.keySet()) if (k.equalsIgnoreCase(path)) return true;
        return false;
    }
    @Override public boolean rawIsList(String path) { String v = props.get(path); return v != null && v.startsWith("["); }
    @Override public java.util.List<String> rawSectionKeys(String path) {
        String prefix = path + ".";
        return props.keySet().stream().filter(k -> k.startsWith(prefix))
            .map(k -> k.substring(prefix.length()).split("\\.", 2)[0]).distinct().collect(java.util.stream.Collectors.toList());
    }
    @Override public Map<String, Object> rawSectionValues(String path) {
        String prefix = path + ".";
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : props.entrySet())
            if (e.getKey().startsWith(prefix)) out.put(e.getKey().substring(prefix.length()), e.getValue());
        return out;
    }
    @Override public String aiStr(String path, String def) { return aiProps.getOrDefault(path, def); }
    @Override public boolean aiBool(String path, boolean def) { String v = aiProps.get(path); return v == null ? def : v.equalsIgnoreCase("true"); }
    @Override public int aiInt(String path, int def) { return parseIntSafe(aiProps.get(path), def); }
    @Override public java.util.List<String> aiStrList(String path) {
        String v = aiProps.get(path);
        return v == null ? java.util.List.of() : java.util.Arrays.stream(v.split(",")).map(String::trim).filter(x -> !x.isEmpty()).collect(java.util.stream.Collectors.toList());
    }
    @Override public java.util.List<String> aiSectionKeys(String path) {
        String prefix = path + ".";
        return aiProps.keySet().stream().filter(k -> k.startsWith(prefix))
            .map(k -> k.substring(prefix.length()).split("\\.", 2)[0]).distinct().collect(java.util.stream.Collectors.toList());
    }
    @Override public Map<String, Object> aiSectionValues(String path) {
        String prefix = path + ".";
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : aiProps.entrySet())
            if (e.getKey().startsWith(prefix)) out.put(e.getKey().substring(prefix.length()), e.getValue());
        return out;
    }
    @Override public boolean aiHas(String path) { return aiProps.containsKey(path); }
    @Override public void cfgWarn(String msg) { mod.log_warning(msg); }
    @Override public void cfgInfo(String msg) { mod.log_info(msg); }
    @Override public int fallbackServerPort() { return 25565; }
    @Override public File getDataDir() { return mod.getDataDirectory().toPath().resolve("data").toFile(); }
    @Override public java.util.Set<String> getChangedOnActivation() { return java.util.Set.of(); }

    /** 极简 YAML 解析（任意层级嵌套 + 数组）。 */
    public static Map<String, String> parseYaml(File file) {
        Map<String, String> out = new LinkedHashMap<>();
        try {
            return parseYamlChecked(file);
        } catch (IOException e) {
            return out;
        }
    }

    private static Map<String, String> parseYamlChecked(File file) throws IOException {
        Map<String, String> out = new LinkedHashMap<>();
        if (!file.exists()) return out;
        record Level(int indent, String prefix) {}
        var stack = new java.util.ArrayDeque<Level>();
        stack.push(new Level(-1, ""));
        for (String raw : Files.readAllLines(file.toPath())) {
            String line = raw;
            int hash = line.indexOf('#');
            if (hash >= 0) line = line.substring(0, hash);
            if (line.isBlank()) continue;
            int indent = line.length() - line.stripLeading().length();
            String trimmed = line.trim();
            if (trimmed.startsWith("- ")) continue;
            int idx = trimmed.indexOf(':');
            if (idx <= 0) continue;
            while (stack.size() > 1 && stack.peek().indent() >= indent) stack.pop();
            String parentPrefix = stack.peek().prefix();
            String key = trimmed.substring(0, idx).trim();
            String value = trimmed.substring(idx + 1).trim();
            if (value.isEmpty()) { stack.push(new Level(indent, parentPrefix + key + ".")); continue; }
            if (value.length() >= 2 && ((value.startsWith("'") && value.endsWith("'")) || (value.startsWith("\"") && value.endsWith("\""))))
                value = value.substring(1, value.length() - 1);
            out.put(parentPrefix + key, value);
        }
        return out;
    }
}
