package agent;

import agent.provider.BotShared;
import java.io.BufferedWriter;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import kotlin.Pair;

/** Bidirectional QQ nickname cache; the OpenID is always the authoritative identity. */
public final class NicknameManagerEngine {
    private static final Pattern OPEN_ID = Pattern.compile("[0-9A-Fa-f]{20,}");
    private static final Map<String, String> NICKNAME_TO_OPEN_ID = new ConcurrentHashMap<>();
    private static final Map<String, String> OPEN_ID_TO_NICKNAME = new ConcurrentHashMap<>();

    private NicknameManagerEngine() {
    }

    private static File dataFile() {
        try {
            File directory = BotShared.INSTANCE.getPlugin().getDataDirectory();
            return directory == null ? null : new File(directory, "nicknames.dat");
        } catch (Exception ignored) {
            return null;
        }
    }

    public static synchronized void load() {
        File file = dataFile();
        if (file == null || !file.exists()) {
            return;
        }
        try {
            for (String line : Files.readAllLines(file.toPath(), StandardCharsets.UTF_8)) {
                String[] parts = line.split("\\t", 2);
                if (parts.length != 2) {
                    continue;
                }
                String nick = parts[0];
                String openId = parts[1];
                if (!safeField(nick) || !safeField(openId) || blank(nick) || blank(openId)) {
                    continue;
                }
                if (isOpenId(nick) && nick.equalsIgnoreCase(openId)) {
                    continue;
                }
                put(nick, openId);
            }
        } catch (Exception ignored) {
            // Preserve the usable in-memory cache on unreadable legacy files.
        }
    }

    public static synchronized void save() {
        File file = dataFile();
        if (file == null) {
            return;
        }
        try {
            File parent = file.getParentFile();
            if (parent != null) Files.createDirectories(parent.toPath());
            try (BufferedWriter writer = Files.newBufferedWriter(file.toPath(), StandardCharsets.UTF_8)) {
                for (Map.Entry<String, String> entry : OPEN_ID_TO_NICKNAME.entrySet()) {
                    writer.write(entry.getValue() + "\t" + entry.getKey());
                    writer.newLine();
                }
            }
        } catch (Exception ignored) {
            // Nicknames are a best-effort cache, not critical plugin state.
        }
    }

    /** @return true only if one side of the mapping changed. */
    public static synchronized boolean put(String nickname, String openId) {
        // nicknames.dat is tab-separated. Never allow an event to inject a second persisted row.
        if (blank(nickname) || blank(openId) || !safeField(nickname) || !safeField(openId)) {
            return false;
        }
        String lower = nickname.toLowerCase(Locale.ROOT);
        String previousOpenId = NICKNAME_TO_OPEN_ID.get(lower);
        String previousNickname = OPEN_ID_TO_NICKNAME.get(openId);
        if (previousNickname != null && !previousNickname.toLowerCase(Locale.ROOT).equals(lower)) {
            NICKNAME_TO_OPEN_ID.remove(previousNickname.toLowerCase(Locale.ROOT), openId);
        }
        if (previousOpenId != null && !previousOpenId.equals(openId)) {
            String formerlyOwned = OPEN_ID_TO_NICKNAME.get(previousOpenId);
            if (formerlyOwned != null && formerlyOwned.toLowerCase(Locale.ROOT).equals(lower)) {
                OPEN_ID_TO_NICKNAME.remove(previousOpenId, formerlyOwned);
            }
        }
        NICKNAME_TO_OPEN_ID.put(lower, openId);
        OPEN_ID_TO_NICKNAME.put(openId, nickname);
        return !openId.equals(previousOpenId) || !nickname.equals(previousNickname);
    }

    public static String getOpenId(String nickname) {
        return NICKNAME_TO_OPEN_ID.get(nickname.toLowerCase(Locale.ROOT));
    }

    public static String getNickname(String openId) {
        return OPEN_ID_TO_NICKNAME.get(openId);
    }

    public static List<Pair<String, String>> matchByPrefix(String prefix) {
        String lower = prefix.toLowerCase(Locale.ROOT);
        List<Pair<String, String>> matches = new ArrayList<>();
        for (Map.Entry<String, String> entry : NICKNAME_TO_OPEN_ID.entrySet()) {
            if (!entry.getKey().startsWith(lower)) {
                continue;
            }
            String openId = entry.getValue();
            String displayName = OPEN_ID_TO_NICKNAME.get(openId);
            if (displayName == null) displayName = entry.getKey();
            if (!isOpenId(displayName)) {
                matches.add(new Pair<>(displayName, openId));
            }
        }
        matches.sort((a, b) -> a.getFirst().compareTo(b.getFirst()));
        return matches;
    }

    public static List<Pair<String, String>> all() {
        List<Pair<String, String>> entries = new ArrayList<>();
        for (Map.Entry<String, String> entry : OPEN_ID_TO_NICKNAME.entrySet()) {
            if (!isOpenId(entry.getValue())) {
                entries.add(new Pair<>(entry.getValue(), entry.getKey()));
            }
        }
        entries.sort((a, b) -> a.getFirst().compareTo(b.getFirst()));
        return entries;
    }

    public static synchronized void clear() {
        NICKNAME_TO_OPEN_ID.clear();
        OPEN_ID_TO_NICKNAME.clear();
    }

    public static int size() {
        return NICKNAME_TO_OPEN_ID.size();
    }

    private static boolean isOpenId(String text) {
        return OPEN_ID.matcher(text).matches();
    }

    private static boolean safeField(String value) {
        for (int i = 0; i < value.length();) {
            int codePoint = value.codePointAt(i);
            if (Character.isISOControl(codePoint) || codePoint == 0x2028 || codePoint == 0x2029) {
                return false;
            }
            i += Character.charCount(codePoint);
        }
        return true;
    }

    private static boolean blank(String value) {
        for (int offset = 0; offset < value.length();) {
            int codePoint = value.codePointAt(offset);
            if (!Character.isWhitespace(codePoint) && !Character.isSpaceChar(codePoint)) {
                return false;
            }
            offset += Character.charCount(codePoint);
        }
        return true;
    }
}
