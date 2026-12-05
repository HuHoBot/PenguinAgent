package agent.update;

import org.junit.Test;
import java.util.List;
import static org.junit.Assert.*;

/** Java clients use the new engine while existing Kotlin/Java addons keep the object facade. */
public class ReleasePolicyEngineTest {
    @Test public void releaseChecksNeverDowngradeOrAcceptMalformedVersions() {
        assertEquals(Integer.valueOf(0), ReleasePolicyEngine.compare("1.23", "1.23.0"));
        assertEquals(Integer.valueOf(-1), ReleasePolicyEngine.compare("1.23-rc.2", "1.23-rc.10"));
        assertNull(ReleasePolicyEngine.compare("../../../evil", "1.23"));
        assertFalse(ReleasePolicyEngine.needs("1.24", "1.23", "1.23"));
        assertTrue(ReleasePolicyEngine.needs("1.22", "1.23", "1.23"));
    }

    @Test public void arbitraryHostsAreNeverPassedToTheGithubProxy() {
        String url = "https://api.github.com/repos/HuHoBot/PenguinAgent/releases";
        List<String> routes = FetchRoutesEngine.candidates(url);
        assertEquals(url, routes.get(0));
        assertTrue(routes.size() > 1);
        assertEquals(1, FetchRoutesEngine.candidates("https://example.com/data").size());
        assertFalse(FetchRoutesEngine.releaseAsset("https://github.com@evil.example/HuHoBot/PenguinAgent/releases/download/v1/x.jar"));
    }
}
