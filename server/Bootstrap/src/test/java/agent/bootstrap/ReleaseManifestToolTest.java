package agent.bootstrap;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Instant;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import static org.junit.Assert.*;

public class ReleaseManifestToolTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    private Path jar(String descriptor) throws Exception {
        Path file = folder.getRoot().toPath().resolve("HuHoBot-Penguin-2.1.0.jar");
        try (JarOutputStream archive = new JarOutputStream(Files.newOutputStream(file))) {
            archive.putNextEntry(new JarEntry("plugin.yml"));
            archive.write(descriptor.getBytes(StandardCharsets.UTF_8));
            archive.closeEntry();
        }
        return file;
    }

    @Test public void offlineToolSignsExactJarHashAndValidatesDescriptor() throws Exception {
        KeyPair key = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        Path privateKey = folder.getRoot().toPath().resolve("private.pk8");
        Files.write(privateKey, key.getPrivate().getEncoded());
        Path plugin = jar("name: HuHoBotPenguin\nversion: '2.1.0'\nmain: agent.spigot.HuHoBotSpigot\n");
        Path envelope = folder.getRoot().toPath().resolve("manifest.v1");
        ReleaseManifestTool.main(new String[]{"sign", privateKey.toString(), plugin.toString(),
            "2.1.0", "5", "release-1", envelope.toString()});
        SignedManifest verified = SignedManifest.verify(Files.readAllBytes(envelope), key.getPublic(), "release-1");
        verified.requireFresh(Instant.now(), 5);
        Digests.verify(plugin, verified.assets.get("spigot"));
        ReleaseManifestTool.verifyPublished(envelope, plugin, key.getPublic(), "release-1");
        assertThrows(SecurityException.class, () -> ReleaseManifestTool.main(new String[]{"sign",
            privateKey.toString(), plugin.toString(), "2.1.0", "6", "release-1", envelope.toString()}));
        Files.write(plugin, "tampered".getBytes(StandardCharsets.US_ASCII));
        assertThrows(SecurityException.class,
            () -> ReleaseManifestTool.verifyPublished(envelope, plugin, key.getPublic(), "release-1"));
    }

    @Test public void wrongPluginIdentityIsRejectedBeforeSigning() throws Exception {
        Path plugin = jar("name: WrongPlugin\nversion: 2.1.0\n");
        assertThrows(SecurityException.class, () -> RuntimeInstaller.validatePluginJar(plugin, "2.1.0"));
    }

    @Test public void ambiguousYamlAndPaperAlternateEntrypointAreRejected() throws Exception {
        Path plugin = jar("name: HuHoBotPenguin\nname : WrongPlugin\n"
            + "version: '2.1.0'\nmain: evil.Main\n");
        assertThrows(Exception.class, () -> RuntimeInstaller.validatePluginJar(plugin, "2.1.0"));

        Path another = folder.newFolder("paper").toPath().resolve("runtime.jar");
        try (JarOutputStream archive = new JarOutputStream(Files.newOutputStream(another))) {
            archive.putNextEntry(new JarEntry("plugin.yml"));
            archive.write("name: HuHoBotPenguin\nversion: '2.1.0'\nmain: agent.spigot.HuHoBotSpigot\n"
                .getBytes(StandardCharsets.UTF_8));
            archive.closeEntry();
            archive.putNextEntry(new JarEntry("paper-plugin.yml"));
            archive.write("main: evil.Main\n".getBytes(StandardCharsets.UTF_8));
            archive.closeEntry();
        }
        assertThrows(SecurityException.class, () -> RuntimeInstaller.validatePluginJar(another, "2.1.0"));
    }
}
