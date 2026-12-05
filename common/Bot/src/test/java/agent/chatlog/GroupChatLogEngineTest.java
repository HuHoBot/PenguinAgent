package agent.chatlog;

import agent.NicknameManagerEngine;
import org.junit.Test;
import java.util.List;
import kotlin.Pair;
import static org.junit.Assert.*;

public class GroupChatLogEngineTest {
    @Test public void chatHistoryIsBoundedIsolatedAndNewestFirst() {
        GroupChatLogEngine.clear();
        for (int i = 0; i < 205; i++) {
            GroupChatLogEngine.record("group-a", "Alice", "message " + i);
        }
        GroupChatLogEngine.record("group-b", "Bob", "other");
        assertEquals(50, GroupChatLogEngine.recent("group-a", 1000).size());
        assertEquals("message 204", GroupChatLogEngine.recent("group-a", 1).get(0).getText());
        assertEquals("message 59", GroupChatLogEngine.search("group-a", "MESSAGE 5", 50).get(0).getText());
        assertEquals("other", GroupChatLogEngine.recent("group-b", 1).get(0).getText());
        assertTrue(GroupChatLogEngine.search("group-b", "\u3000", 10).isEmpty());
        for (int i = 0; i < 256; i++) {
            GroupChatLogEngine.record("group-" + i, "A", "test");
        }
        assertTrue(GroupChatLogEngine.recent("group-a", 1).isEmpty());
        GroupChatLogEngine.clear();
    }

    @Test public void nicknameLookupUsesOpenIdNotUntrustedDisplayNameAsIdentity() {
        NicknameManagerEngine.clear();
        assertTrue(NicknameManagerEngine.put("Alice", "id-one"));
        assertFalse(NicknameManagerEngine.put("Alice", "id-one"));
        assertEquals("id-one", NicknameManagerEngine.getOpenId("ALICE"));
        assertEquals("Alice", NicknameManagerEngine.getNickname("id-one"));
        List<Pair<String, String>> matches = NicknameManagerEngine.matchByPrefix("aL");
        assertEquals(1, matches.size());
        assertEquals("Alice", matches.get(0).getFirst());
        assertEquals("id-one", matches.get(0).getSecond());
        assertFalse(NicknameManagerEngine.put("\u3000", "id-two"));
        assertFalse(NicknameManagerEngine.put("A\tbogus\nVictim", "attacker"));
        assertFalse(NicknameManagerEngine.put("Victim", "attacker\nInjected"));
        assertNull(NicknameManagerEngine.getOpenId("victim"));
        assertTrue(NicknameManagerEngine.put("Bob", "id-one"));
        assertNull(NicknameManagerEngine.getOpenId("Alice"));
        assertTrue(NicknameManagerEngine.matchByPrefix("Ali").isEmpty());
        assertEquals("id-one", NicknameManagerEngine.getOpenId("Bob"));
        assertTrue(NicknameManagerEngine.put("Bob", "id-two"));
        assertNull(NicknameManagerEngine.getNickname("id-one"));
        assertEquals("Bob", NicknameManagerEngine.getNickname("id-two"));
        assertTrue(NicknameManagerEngine.put("ABCDEFABCDEFABCDEFAB", "ABCDEFABCDEFABCDEFAB"));
        assertEquals(1, NicknameManagerEngine.all().size());
        NicknameManagerEngine.clear();
    }
}
