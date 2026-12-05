package agent.bootstrap;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import static org.junit.Assert.*;

/** Executable attacker/mirror scenarios; network trust mechanics have separate SafeHttp tests. */
public class RuntimeInstallerTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();
    private static final String MANIFEST_URL = "https://metadata.example/stable.manifest.v1";
    private static final String DISCOVERY_URL = "https://directory.example/v1/discovery";

    private static byte[] pluginJar() throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (JarOutputStream jar = new JarOutputStream(output)) {
            jar.putNextEntry(new JarEntry("plugin.yml"));
            jar.write("name: HuHoBotPenguin\nversion: '2.1.0'\nmain: agent.spigot.HuHoBotSpigot\n"
                .getBytes(StandardCharsets.UTF_8));
            jar.closeEntry();
        }
        return output.toByteArray();
    }

    private static byte[] envelope(KeyPair signer, byte[] jar, long sequence) throws Exception {
        long now = Instant.now().getEpochSecond();
        String payload = "PENGUIN-MANIFEST/1\nproduct=HuHoBot/PenguinAgent\nchannel=stable\n"
            + "sequence=" + sequence + "\nissued=" + (now - 10) + "\nexpires=" + (now + 3600)
            + "\nversion=2.1.0\ntag=v2.1.0\nasset=spigot|HuHoBot-Penguin-2.1.0.jar|"
            + jar.length + "|" + Digests.sha256(jar) + "\n";
        return SignedManifest.sign(payload.getBytes(StandardCharsets.US_ASCII), signer.getPrivate(), "release-1");
    }

    private static final class FakeTransport implements HttpTransport {
        byte[] envelope, jar;
        boolean badOwner = true;
        final List<String> attempted = new CopyOnWriteArrayList<>();
        FakeTransport(byte[] envelope, byte[] jar) { this.envelope = envelope; this.jar = jar; }
        @Override public byte[] getBytes(String url, int maximum) throws IOException {
            byte[] value;
            if (url.equals(MANIFEST_URL)) value = envelope;
            else if (url.equals(DISCOVERY_URL)) value = ("{\"schema\":1,\"mirrors\":[{\"id\":\"attacker\","
                + "\"baseUrl\":\"https://volunteer.example\",\"tier\":0}]}").getBytes(StandardCharsets.UTF_8);
            else throw new IOException("unknown metadata URL");
            if (value.length > maximum) throw new IOException("oversize");
            return value;
        }
        @Override public void download(String url, OutputStream destination, long maximum, long timeoutMillis)
                throws IOException {
            attempted.add(url);
            byte[] bytes = jar.clone();
            if (badOwner && url.startsWith("https://owned.example/")) bytes[bytes.length - 1] ^= 1;
            if (!url.startsWith("https://owned.example/") && !url.startsWith("https://volunteer.example/")) {
                throw new IOException("forced unavailable fallback");
            }
            destination.write(bytes);
        }
        @Override public long latencyMillis(String url) {
            return url.contains("volunteer") ? 1 : 1000;
        }
    }

    private RuntimeInstaller installer(FakeTransport fake, VerifiedCache cache, KeyPair signer) {
        return new RuntimeInstaller(fake, cache, signer.getPublic(), "release-1",
            MANIFEST_URL, DISCOVERY_URL, List.of("https://owned.example"), List.of(), "", ignored -> { });
    }

    @Test public void poisonedOwnerIsRejectedThenVolunteerBytesAreRehashed() throws Exception {
        KeyPair signer = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        byte[] jar = pluginJar();
        FakeTransport fake = new FakeTransport(envelope(signer, jar, 1), jar);
        VerifiedCache cache = new VerifiedCache(folder.newFolder("cache").toPath());
        VerifiedCache.Entry loaded = installer(fake, cache, signer).prepare();
        assertEquals(2, fake.attempted.size());
        assertTrue("owner tier must be attempted even if slower", fake.attempted.get(0).contains("owned.example"));
        assertTrue(fake.attempted.get(1).contains("volunteer.example"));
        Digests.verify(loaded.file, loaded.manifest.assets.get("spigot"));
        assertNotNull(cache.cached(signer.getPublic(), "release-1", 1));
    }

    @Test public void unsignedManifestTamperingNeverReachesJarDownload() throws Exception {
        KeyPair signer = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        byte[] jar = pluginJar();
        byte[] tampered = envelope(signer, jar, 1);
        int index = new String(tampered, StandardCharsets.US_ASCII).indexOf("signature=") + 10;
        tampered[index] = tampered[index] == 'A' ? (byte) 'B' : (byte) 'A';
        FakeTransport fake = new FakeTransport(tampered, jar);
        VerifiedCache cache = new VerifiedCache(folder.newFolder("cache").toPath());
        assertThrows(SecurityException.class, () -> installer(fake, cache, signer).prepare());
        assertTrue(fake.attempted.isEmpty());
        assertNull(cache.accepted(signer.getPublic(), "release-1", 1));
    }

    @Test public void damagedAcceptedJarCanRepairOnlineWithoutLosingRollbackFloor() throws Exception {
        KeyPair signer = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        byte[] jar = pluginJar();
        FakeTransport fake = new FakeTransport(envelope(signer, jar, 2), jar);
        fake.badOwner = false;
        VerifiedCache cache = new VerifiedCache(folder.newFolder("cache").toPath());
        VerifiedCache.Entry first = installer(fake, cache, signer).prepare();
        Files.write(first.file, "tampered".getBytes(StandardCharsets.US_ASCII));
        fake.attempted.clear();
        VerifiedCache.Entry repaired = installer(fake, cache, signer).prepare();
        assertEquals(1, fake.attempted.size());
        Digests.verify(repaired.file, repaired.manifest.assets.get("spigot"));
        fake.envelope = envelope(signer, jar, 1);
        fake.attempted.clear();
        VerifiedCache.Entry offline = installer(fake, cache, signer).prepare();
        assertEquals(2, offline.manifest.sequence);
        assertTrue("rollback manifest must not trigger downloads", fake.attempted.isEmpty());
    }
}
