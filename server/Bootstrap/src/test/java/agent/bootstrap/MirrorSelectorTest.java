package agent.bootstrap;

import org.junit.Test;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Instant;
import java.util.List;
import static org.junit.Assert.*;

public class MirrorSelectorTest {
    private static SignedManifest manifest() throws Exception {
        KeyPair keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        long now = Instant.now().getEpochSecond();
        String text = "PENGUIN-MANIFEST/1\nproduct=HuHoBot/PenguinAgent\nchannel=stable\n"
            + "sequence=1\nissued=" + (now - 1) + "\nexpires=" + (now + 3600)
            + "\nversion=2.1.0\ntag=v2.1.0\nasset=spigot|HuHoBot-Penguin-2.1.0.jar|10|"
            + "d".repeat(64) + "\n";
        return SignedManifest.verify(SignedManifest.sign(text.getBytes(StandardCharsets.US_ASCII),
            keys.getPrivate(), "release-1"), keys.getPublic(), "release-1");
    }

    @Test public void untrustedWorkerCannotPromoteVolunteerAboveOwner() throws Exception {
        List<String> volunteers = MirrorDiscovery.parse(("{\"schema\":1,\"mirrors\":[{\"id\":\"owner\","
            + "\"baseUrl\":\"https://volunteer.example\",\"tier\":0}]}")
            .getBytes(StandardCharsets.UTF_8));
        SignedManifest manifest = manifest();
        List<MirrorSelector.Mirror> routes = MirrorSelector.candidates(manifest, manifest.assets.get("spigot"),
            List.of("https://owned.example"), volunteers, List.of("https://mirror.example"),
            "https://cf.example");
        List<MirrorSelector.Mirror> ranked = MirrorSelector.rank(routes,
            mirror -> mirror.tier == MirrorSelector.OWNER ? 900 : 1);
        assertEquals(MirrorSelector.OWNER, ranked.get(0).tier);
        assertEquals(MirrorSelector.VOLUNTEER, ranked.get(1).tier);
        assertEquals(MirrorSelector.GITHUB, ranked.get(ranked.size() - 1).tier);
        assertTrue(ranked.get(0).url.endsWith("/v1/blobs/sha256/" + "d".repeat(64)));
    }

    @Test public void ranksByLatencyInsideEachTrustTier() {
        List<MirrorSelector.Mirror> entries = List.of(
            new MirrorSelector.Mirror("slow", MirrorSelector.OWNER, "https://slow.example/x", "https://slow.example/", 0),
            new MirrorSelector.Mirror("fast", MirrorSelector.OWNER, "https://fast.example/x", "https://fast.example/", 0));
        List<MirrorSelector.Mirror> ranked = MirrorSelector.rank(entries,
            entry -> entry.id.equals("fast") ? 10 : 200);
        assertEquals("fast", ranked.get(0).id);
    }
}
