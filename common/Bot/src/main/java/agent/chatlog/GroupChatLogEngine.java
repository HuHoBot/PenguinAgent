package agent.chatlog;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Bounded process-local chat history; no group messages are persisted to disk. */
public final class GroupChatLogEngine {
    private static final int MAX_PER_GROUP = 200;
    private static final int MAX_GROUPS = 256;
    private static final Map<String, ArrayDeque<GroupChatLog.Entry>> GROUPS = new LinkedHashMap<>();

    private GroupChatLogEngine() {
    }

    public static synchronized void record(String openId, String name, String text) {
        if (blank(openId) || blank(text)) {
            return;
        }
        ArrayDeque<GroupChatLog.Entry> queue = GROUPS.get(openId);
        if (queue == null) {
            queue = new ArrayDeque<>();
            GROUPS.put(openId, queue);
        }
        queue.addLast(new GroupChatLog.Entry(truncate(name, 64), truncate(text, 1000), System.currentTimeMillis()));
        while (queue.size() > MAX_PER_GROUP) {
            queue.removeFirst();
        }
        while (GROUPS.size() > MAX_GROUPS) {
            GROUPS.remove(GROUPS.keySet().iterator().next());
        }
    }

    public static synchronized List<GroupChatLog.Entry> recent(String openId, int limit) {
        return scan(openId, null, limit);
    }

    public static synchronized List<GroupChatLog.Entry> search(String openId, String keyword, int limit) {
        if (blank(keyword)) {
            return Collections.emptyList();
        }
        return scan(openId, keyword.toLowerCase(Locale.ROOT), limit);
    }

    private static List<GroupChatLog.Entry> scan(String openId, String needle, int limit) {
        ArrayDeque<GroupChatLog.Entry> queue = GROUPS.get(openId);
        if (queue == null) {
            return Collections.emptyList();
        }
        int maximum = Math.max(1, Math.min(limit, 50));
        List<GroupChatLog.Entry> result = new ArrayList<>(maximum);
        Iterator<GroupChatLog.Entry> newestFirst = queue.descendingIterator();
        while (newestFirst.hasNext() && result.size() < maximum) {
            GroupChatLog.Entry entry = newestFirst.next();
            if (needle == null || entry.getText().toLowerCase(Locale.ROOT).contains(needle)
                    || entry.getName().toLowerCase(Locale.ROOT).contains(needle)) {
                result.add(entry);
            }
        }
        return result;
    }

    public static synchronized void clear() {
        GROUPS.clear();
    }

    private static String truncate(String value, int length) {
        return value.length() <= length ? value : value.substring(0, length);
    }

    private static boolean blank(String value) {
        for (int i = 0; i < value.length();) {
            int cp = value.codePointAt(i);
            if (!Character.isWhitespace(cp) && !Character.isSpaceChar(cp)) {
                return false;
            }
            i += Character.charCount(cp);
        }
        return true;
    }
}
