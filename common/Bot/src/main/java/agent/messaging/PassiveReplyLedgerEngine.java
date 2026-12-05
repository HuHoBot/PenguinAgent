package agent.messaging;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import kotlin.Pair;
import kotlin.jvm.functions.Function0;

/** Fixed 60-minute per-message window with bounded group/message memory and atomic reservations. */
public final class PassiveReplyLedgerEngine {
    private static final long TTL_MS = 60 * 60_000L;
    private final Function0<Long> clock;
    private final int maxGroups;
    private final int maxMessagesPerGroup;
    private final LinkedHashMap<String, LinkedHashMap<String, Window>> groups = new LinkedHashMap<>();

    private static final class Window {
        final long arrivedAt;
        int sequence;

        Window(long arrivedAt) {
            this.arrivedAt = arrivedAt;
        }
    }

    public PassiveReplyLedgerEngine(Function0<Long> clock, int maxGroups, int maxMessagesPerGroup) {
        this.clock = clock;
        this.maxGroups = Math.max(1, maxGroups);
        this.maxMessagesPerGroup = Math.max(1, maxMessagesPerGroup);
    }

    public synchronized void note(String group, String messageId) {
        if (blank(group) || blank(messageId)) return;
        long now = clock.invoke();
        prune(now);
        LinkedHashMap<String, Window> messages = groups.get(group);
        if (messages == null) {
            messages = new LinkedHashMap<>();
            groups.put(group, messages);
        }
        if (!messages.containsKey(messageId)) messages.put(messageId, new Window(now));
        while (messages.size() > maxMessagesPerGroup) removeOldest(messages);
        while (groups.size() > maxGroups) removeOldest(groups);
    }

    public synchronized Pair<String, Integer> take(String group, int maximum, String messageId) {
        long now = clock.invoke();
        LinkedHashMap<String, Window> messages = groups.get(group);
        if (messages == null) return null;
        int quota = Math.max(1, Math.min(maximum, 50));
        Map.Entry<String, Window> candidate = null;
        for (Map.Entry<String, Window> entry : messages.entrySet()) {
            if (messageId != null && !entry.getKey().equals(messageId)) continue;
            Window window = entry.getValue();
            if (now - window.arrivedAt >= TTL_MS || window.sequence >= quota) continue;
            candidate = entry;
            if (messageId != null) break;
        }
        if (candidate == null) {
            prune(now);
            return null;
        }
        return new Pair<>(candidate.getKey(), ++candidate.getValue().sequence);
    }

    public synchronized void clear() {
        groups.clear();
    }

    private void prune(long now) {
        for (Iterator<Map.Entry<String, LinkedHashMap<String, Window>>> groupsIt = groups.entrySet().iterator();
             groupsIt.hasNext();) {
            LinkedHashMap<String, Window> messages = groupsIt.next().getValue();
            for (Iterator<Window> it = messages.values().iterator(); it.hasNext();) {
                if (now - it.next().arrivedAt >= TTL_MS) it.remove();
            }
            if (messages.isEmpty()) groupsIt.remove();
        }
    }

    private static <K, V> void removeOldest(LinkedHashMap<K, V> values) {
        Iterator<K> it = values.keySet().iterator();
        if (it.hasNext()) {
            it.next();
            it.remove();
        }
    }

    private static boolean blank(String text) {
        for (int i = 0; i < text.length();) {
            int cp = text.codePointAt(i);
            if (!Character.isWhitespace(cp) && !Character.isSpaceChar(cp)) return false;
            i += Character.charCount(cp);
        }
        return true;
    }
}
