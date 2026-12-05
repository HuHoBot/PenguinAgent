package agent.bootstrap;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Instant;
import java.util.Properties;

/** Offline publisher; private PKCS#8 key is read from an operator-owned path, never bundled. */
public final class ReleaseManifestTool {
    private ReleaseManifestTool() { }

    public static void main(String[] args) throws Exception {
        if (args.length == 3 && "verify".equals(args[0])) {
            verifyPublished(Path.of(args[1]), Path.of(args[2]));
            return;
        }
        if (args.length != 7 || !"sign".equals(args[0])) {
            throw new IllegalArgumentException("用法: sign <private.pk8> <full-plugin.jar> <version> <sequence> <key-id> <output.manifest.v1>；或 verify <manifest.v1> <full-plugin.jar>");
        }
        Path keyPath = Path.of(args[1]);
        Path jar = Path.of(args[2]);
        Path destination = Path.of(args[6]);
        if (!Files.isRegularFile(keyPath, LinkOption.NOFOLLOW_LINKS)
                || !Files.isRegularFile(jar, LinkOption.NOFOLLOW_LINKS)
                || Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
            throw new SecurityException("密钥/JAR 必须是正常文件，且不得覆盖已有发布清单");
        }
        String version = args[3];
        long sequence = Long.parseLong(args[4]);
        long now = Instant.now().getEpochSecond();
        RuntimeInstaller.validatePluginJar(jar, version);
        long size = Files.size(jar);
        if (size < 1 || size > 100L * 1024 * 1024) throw new SecurityException("JAR 大小超出限制");
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream input = Files.newInputStream(jar, StandardOpenOption.READ)) {
            byte[] buffer = new byte[65536];
            for (int n; (n = input.read(buffer)) >= 0;) digest.update(buffer, 0, n);
        }
        String payload = "PENGUIN-MANIFEST/1\nproduct=HuHoBot/PenguinAgent\nchannel=stable\n"
            + "sequence=" + sequence + "\nissued=" + now + "\nexpires=" + (now + 6 * 24 * 3600L)
            + "\nversion=" + version + "\ntag=v" + version + "\nasset=spigot|" + jar.getFileName()
            + "|" + size + "|" + Digests.hex(digest.digest()) + "\n";
        byte[] keyBytes = Files.readAllBytes(keyPath);
        if (keyBytes.length > 512) throw new SecurityException("私钥格式无效");
        PrivateKey privateKey = KeyFactory.getInstance("Ed25519").generatePrivate(new PKCS8EncodedKeySpec(keyBytes));
        byte[] envelope = SignedManifest.sign(payload.getBytes(StandardCharsets.US_ASCII), privateKey, args[5]);
        Files.write(destination, envelope, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        System.out.println("签名清单已生成，先上传已验哈希的 JAR，再发布清单: " + destination);
    }

    private static void verifyPublished(Path envelopePath, Path jar) throws Exception {
        if (!Files.isRegularFile(envelopePath, LinkOption.NOFOLLOW_LINKS)
                || Files.size(envelopePath) > 100_000
                || !Files.isRegularFile(jar, LinkOption.NOFOLLOW_LINKS)) {
            throw new SecurityException("清单或插件文件格式无效");
        }
        Properties trust = new Properties();
        try (InputStream stream = ReleaseManifestTool.class.getResourceAsStream("/bootstrap-trust.properties")) {
            if (stream == null) throw new SecurityException("没有内置离线验签公钥");
            trust.load(stream);
        }
        verifyPublished(envelopePath, jar,
            SignedManifest.publicKey(trust.getProperty("public-key-x509", "")),
            trust.getProperty("key-id", ""));
    }

    static void verifyPublished(Path envelopePath, Path jar, java.security.PublicKey key, String keyId)
            throws Exception {
        if (!Files.isRegularFile(envelopePath, LinkOption.NOFOLLOW_LINKS)
                || Files.size(envelopePath) > 100_000
                || !Files.isRegularFile(jar, LinkOption.NOFOLLOW_LINKS)) {
            throw new SecurityException("清单或插件文件格式无效");
        }
        SignedManifest manifest = SignedManifest.verify(Files.readAllBytes(envelopePath), key, keyId);
        manifest.requireFresh(Instant.now(), 1);
        SignedManifest.Asset asset = manifest.assets.get("spigot");
        if (!jar.getFileName().toString().equals(asset.fileName)) {
            throw new SecurityException("待发布 JAR 文件名与签名清单不一致");
        }
        Digests.verify(jar, asset);
        RuntimeInstaller.validatePluginJar(jar, manifest.version);
        System.out.println("公钥签名、发布序号、JAR 大小/SHA-256、平台入口均已验证：" + manifest.version);
    }
}
