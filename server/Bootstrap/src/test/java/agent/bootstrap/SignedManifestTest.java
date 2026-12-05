package agent.bootstrap;

import org.junit.Test;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Instant;
import java.util.Base64;
import static org.junit.Assert.*;

public class SignedManifestTest {
    private static byte[] payload(long issued, long expires, String asset) {
        String content = "PENGUIN-MANIFEST/1\nproduct=HuHoBot/PenguinAgent\nchannel=stable\n"
            + "sequence=7\nissued=" + issued + "\nexpires=" + expires
            + "\nversion=2.1.0\ntag=v2.1.0\nasset=" + asset + "\n";
        return content.getBytes(StandardCharsets.US_ASCII);
    }

    private static KeyPair keys() throws Exception {
        return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
    }

    @Test public void authenticMetadataPinsIdentityAndExpiration() throws Exception {
        KeyPair release = keys();
        long now = Instant.now().getEpochSecond();
        String asset = "spigot|HuHoBot-Penguin-2.1.0.jar|100|" + "a".repeat(64);
        byte[] envelope = SignedManifest.sign(payload(now - 30, now + 3600, asset), release.getPrivate(), "release-1");
        SignedManifest verified = SignedManifest.verify(envelope,
            SignedManifest.publicKey(Base64.getEncoder().encodeToString(release.getPublic().getEncoded())), "release-1");
        verified.requireFresh(Instant.ofEpochSecond(now), 7);
        assertEquals(7L, verified.sequence);
        assertEquals(100L, verified.assets.get("spigot").length);
        assertEquals("a".repeat(64), verified.assets.get("spigot").sha256);
        assertThrows(SecurityException.class, () -> verified.requireFresh(Instant.ofEpochSecond(now), 8));
        assertThrows(SecurityException.class, () -> verified.requireFresh(Instant.ofEpochSecond(now + 4000), 7));
    }

    @Test public void modifiedSignatureWrongKeyAndNonCanonicalEnvelopeFailClosed() throws Exception {
        KeyPair release = keys();
        long now = Instant.now().getEpochSecond();
        byte[] envelope = SignedManifest.sign(payload(now - 1, now + 60,
            "spigot|x.jar|1|" + "b".repeat(64)), release.getPrivate(), "release-1");
        String text = new String(envelope, StandardCharsets.US_ASCII);
        assertThrows(SecurityException.class, () -> SignedManifest.verify(envelope, keys().getPublic(), "release-1"));
        assertThrows(SecurityException.class, () -> SignedManifest.verify(
            text.replace("kid=release-1", "kid=release-2").getBytes(StandardCharsets.US_ASCII),
            release.getPublic(), "release-1"));
        assertThrows(SecurityException.class, () -> SignedManifest.verify(
            text.replace("\n", "\r\n").getBytes(StandardCharsets.US_ASCII), release.getPublic(), "release-1"));
        assertThrows(SecurityException.class, () -> SignedManifest.verify(
            (text + "extra=x\n").getBytes(StandardCharsets.US_ASCII), release.getPublic(), "release-1"));
        char[] altered = text.toCharArray();
        int payloadStart = text.indexOf("payload=") + 8;
        altered[payloadStart] = altered[payloadStart] == 'A' ? 'B' : 'A';
        assertThrows(SecurityException.class, () -> SignedManifest.verify(
            new String(altered).getBytes(StandardCharsets.US_ASCII), release.getPublic(), "release-1"));
    }

    @Test public void signingRefusesDuplicatePlatformsOrTraversalPaths() throws Exception {
        KeyPair release = keys();
        long now = Instant.now().getEpochSecond();
        String safe = "spigot|a.jar|10|" + "c".repeat(64);
        assertThrows(SecurityException.class, () -> SignedManifest.sign(
            payload(now, now + 60, safe + "\nasset=" + safe), release.getPrivate(), "release-1"));
        assertThrows(SecurityException.class, () -> SignedManifest.sign(
            payload(now, now + 60, "spigot|../a.jar|10|" + "c".repeat(64)), release.getPrivate(), "release-1"));
    }
}
