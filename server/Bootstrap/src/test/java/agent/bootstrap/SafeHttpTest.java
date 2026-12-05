package agent.bootstrap;

import org.junit.Test;
import java.net.InetAddress;
import static org.junit.Assert.*;

public class SafeHttpTest {
    @Test public void rejectPrivateMappedAndDocumentationAddresses() throws Exception {
        for (String ip : new String[]{"127.0.0.1", "10.0.0.1", "100.64.1.1", "169.254.169.254",
                "192.0.2.1", "198.51.100.2", "203.0.113.5", "::1", "fc00::1",
                "fe80::1", "2001:db8::1", "2002:0a00:0001::1", "::ffff:10.0.0.1"}) {
            assertFalse(ip, SafeHttp.isPublicAddress(InetAddress.getByName(ip)));
        }
        assertTrue(SafeHttp.isPublicAddress(InetAddress.getByName("8.8.8.8")));
        assertTrue(SafeHttp.isPublicAddress(InetAddress.getByName("114.114.114.114")));
        assertTrue(SafeHttp.isPublicAddress(InetAddress.getByName("2606:4700:4700::1111")));
    }

    @Test public void rejectInsecureOriginsAndCrossSitePaths() {
        for (String url : new String[]{"http://example.com", "https://user:pass@example.com",
                "https://localhost", "https://127.0.0.1", "https://example.com:8443",
                "https://example.com/%2e%2e/secrets", "https://example.com/#fragment"}) {
            assertThrows(url, SecurityException.class, () -> SafeHttp.safeUrl(url));
        }
        assertEquals("example.com", SafeHttp.safeBase("https://example.com/").host());
        assertThrows(SecurityException.class, () -> SafeHttp.safeBase("https://example.com/private"));
        assertThrows(SecurityException.class, () -> SafeHttp.create("doh",
            "https://dns.google/dns-query", java.util.List.of("127.0.0.1")));
    }
}
