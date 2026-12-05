package agent.bootstrap;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Cloudflare discovery supplies *untrusted routing hints*, never digest/version/signing keys. */
public final class MirrorDiscovery {
    private MirrorDiscovery() { }

    public static List<String> parse(byte[] json) {
        if (json.length > 32_768) throw new SecurityException("镜像目录超过上限");
        JsonObject root = JsonParser.parseString(new String(json, StandardCharsets.UTF_8)).getAsJsonObject();
        if (!root.has("schema") || root.get("schema").getAsInt() != 1
                || !root.has("mirrors") || !root.get("mirrors").isJsonArray()) {
            throw new SecurityException("镜像目录结构无效");
        }
        JsonArray mirrors = root.getAsJsonArray("mirrors");
        if (mirrors.size() > 32) throw new SecurityException("镜像目录包含过多节点");
        List<String> bases = new ArrayList<>();
        for (JsonElement element : mirrors) {
            JsonObject entry = element.getAsJsonObject();
            if (!entry.has("id") || !entry.has("baseUrl") || !entry.get("id").getAsString()
                    .matches("[A-Za-z0-9_-]{1,48}")) throw new SecurityException("镜像节点描述无效");
            String base = entry.get("baseUrl").getAsString();
            SafeHttp.safeBase(base);
            if (!bases.contains(base)) bases.add(base);
        }
        return bases;
    }
}
