package agent.state;

import org.junit.Test;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import static org.junit.Assert.*;

public class SimpleYamlEngineJavaTest {
    @Test public void parsesPermissionGroupListsAndPreservesNumericTypes() {
        String document = "groups:\n  - name: builders\n    members: [alice, bob]\n    admin: false\nversion: 2147483648\n";
        Map<String, Object> values = SimpleYamlEngine.parse(document);
        List<?> groups = (List<?>) values.get("groups");
        assertEquals(1, groups.size());
        Map<?, ?> builders = (Map<?, ?>) groups.get(0);
        assertEquals(Arrays.asList("alice", "bob"), builders.get("members"));
        assertEquals(Boolean.FALSE, builders.get("admin"));
        assertEquals(2147483648L, values.get("version"));
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsDuplicateKeys() {
        SimpleYamlEngine.parse("enabled: true\nenabled: false\n");
    }
}
