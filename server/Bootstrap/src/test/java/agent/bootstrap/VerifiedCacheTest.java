package agent.bootstrap;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Instant;
import static org.junit.Assert.*;

public class VerifiedCacheTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test public void offlineLastKnownGoodIsRehashedAndNotARollback() throws Exception {
        KeyPair release = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        byte[] jar = "known-good-content".getBytes(StandardCharsets.US_ASCII);
        String hash = Digests.sha256(jar);
        long now = Instant.now().getEpochSecond();
        String payload = "PENGUIN-MANIFEST/1\nproduct=HuHoBot/PenguinAgent\nchannel=stable\n"
            + "sequence=42\nissued=" + now + "\nexpires=" + (now + 1800)
            + "\nversion=2.1.0\ntag=v2.1.0\nasset=spigot|x.jar|" + jar.length + "|" + hash + "\n";
        byte[] envelope = SignedManifest.sign(payload.getBytes(StandardCharsets.US_ASCII),
            release.getPrivate(), "release-1");
        SignedManifest manifest = SignedManifest.verify(envelope, release.getPublic(), "release-1");
        Path root = folder.newFolder("verified").toPath();
        VerifiedCache cache = new VerifiedCache(root);
        Path temp = cache.createTemp();
        Files.write(temp, jar);
        cache.publish(temp, manifest.assets.get("spigot"));
        cache.accept(envelope, manifest, cache.assetPath(manifest.assets.get("spigot")));
        VerifiedCache.Entry stored = cache.cached(release.getPublic(), "release-1", 1);
        assertEquals(42, stored.manifest.sequence);
        assertFalse(Files.exists(root.resolve("accepted.state"))); // one atomic signed rollback checkpoint
        assertThrows(SecurityException.class, () -> manifest.requireFresh(Instant.ofEpochSecond(now + 2000), 1));
        assertNotNull(cache.cached(release.getPublic(), "release-1", 1)); // offline reuse of prior accepted bytes
        assertThrows(SecurityException.class, () -> cache.cached(release.getPublic(), "release-1", 43));
        Files.write(stored.file, "poisoned".getBytes(StandardCharsets.US_ASCII));
        assertThrows(SecurityException.class, () -> cache.cached(release.getPublic(), "release-1", 1));
    }

    @Test public void symbolicLinkInCachePathFailsBeforeExecution() throws Exception {
        Path real = folder.newFolder("real").toPath();
        Path link = folder.getRoot().toPath().resolve("linked");
        Files.createSymbolicLink(link, real);
        assertThrows(SecurityException.class, () -> new VerifiedCache(link.resolve("child")));
    }
}
