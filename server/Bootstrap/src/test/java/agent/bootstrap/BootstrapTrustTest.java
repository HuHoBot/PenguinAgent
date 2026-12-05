package agent.bootstrap;

import org.junit.Test;
import java.io.InputStream;
import java.util.Properties;
import static org.junit.Assert.*;

public class BootstrapTrustTest {
    @Test public void bundledBootstrapHasValidPinnedOwnerPublicKey() throws Exception {
        Properties properties = new Properties();
        try (InputStream input = getClass().getClassLoader().getResourceAsStream("bootstrap-trust.properties")) {
            assertNotNull(input);
            properties.load(input);
        }
        String key = properties.getProperty("public-key-x509", "");
        assertFalse("A distributed bootstrap must not have an empty trust root", key.isBlank());
        assertEquals("EdDSA", SignedManifest.publicKey(key).getAlgorithm());
        assertEquals("release-1", properties.getProperty("key-id"));
    }
}
