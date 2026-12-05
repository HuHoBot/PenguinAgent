package agent.state;

import agent.provider.BotShared;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Persistent group-name cache. OpenIDs, not mutable names, are the group identity. */
public final class GroupDirectoryEngine {
    private static final long CACHE_TTL_MILLIS = 30 * 60 * 1000L;
    private static final Map<String, Entry> ENTRIES = new ConcurrentHashMap<>();

    private GroupDirectoryEngine() {
    }

    private static final class Entry {
        final String name;
        final long fetchedAt;

        Entry(String name, long fetchedAt) {
            this.name = name;
            this.fetchedAt = fetchedAt;
        }
    }

    private static File dataFile() {
        try {
            File directory = BotShared.INSTANCE.getPlugin().getDataDirectory();
            return directory == null ? null : new File(directory, "group-names.dat");
        } catch (Exception ignored) {
            return null;
        }
    }

    public static void load() {
        File file = dataFile();
        if (file == null || !file.exists()) {
            return;
        }
        try {
            for (String line : Files.readAllLines(file.toPath(), StandardCharsets.UTF_8)) {
                String[] columns = line.split("\\t", 3);
                if (columns.length == 3) {
                    long timestamp;
                    try {
                        timestamp = Long.parseLong(columns[2]);
                    } catch (NumberFormatException ignored) {
                        timestamp = 0L;
                    }
                    ENTRIES.put(columns[0], new Entry(columns[1], timestamp));
                }
            }
        } catch (Exception ignored) {
            // Do not discard the existing in-memory cache on a damaged file.
        }
    }

    public static void save() {
        File file = dataFile();
        if (file == null) {
            return;
        }
        try {
            File parent = file.getParentFile();
            if (parent != null) {
                Files.createDirectories(parent.toPath());
            }
            try (java.io.BufferedWriter writer = Files.newBufferedWriter(file.toPath(), StandardCharsets.UTF_8)) {
                for (Map.Entry<String, Entry> entry : ENTRIES.entrySet()) {
                    writer.write(entry.getKey() + "\t" + entry.getValue().name + "\t" + entry.getValue().fetchedAt);
                    writer.newLine();
                }
            }
        } catch (Exception ignored) {
            // Best-effort cache; never block QQ messages for a disk error.
        }
    }

    public static void put(String openId, String name) {
        if (blank(openId) || blank(name)) {
            return;
        }
        ENTRIES.put(openId, new Entry(name, System.currentTimeMillis()));
    }

    private static boolean blank(String text) {
        for (int offset = 0; offset < text.length();) {
            int codePoint = text.codePointAt(offset);
            if (!Character.isWhitespace(codePoint) && !Character.isSpaceChar(codePoint)) {
                return false;
            }
            offset += Character.charCount(codePoint);
        }
        return true;
    }

    public static void markAdded(String openId) {
        ENTRIES.remove(openId);
        save();
    }

    public static String nameOf(String openId) {
        Entry entry = ENTRIES.get(openId);
        return entry == null ? null : entry.name;
    }

    public static Map<String, String> snapshot() {
        Map<String, String> names = new HashMap<>();
        for (Map.Entry<String, Entry> entry : ENTRIES.entrySet()) {
            names.put(entry.getKey(), entry.getValue().name);
        }
        return names;
    }

    public static boolean isStale(String openId) {
        Entry entry = ENTRIES.get(openId);
        return entry == null || System.currentTimeMillis() - entry.fetchedAt >= CACHE_TTL_MILLIS;
    }

    public static Set<String> knownOpenIds() {
        return new HashSet<>(ENTRIES.keySet());
    }
}
