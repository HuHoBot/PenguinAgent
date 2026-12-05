package agent.bootstrap;

import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.time.Instant;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/** Strict, canonical, Ed25519-signed release metadata; mirrors never supply trusted checksums. */
public final class SignedManifest {
    private static final byte[] DOMAIN = "PenguinAgent/signed-dependencies/v1\0".getBytes(StandardCharsets.US_ASCII);
    private static final String ENVELOPE = "PENGUIN-ENVELOPE/1";
    private static final String MANIFEST = "PENGUIN-MANIFEST/1";
    private static final Pattern SAFE_NAME = Pattern.compile("[A-Za-z0-9._-]{1,120}\\.jar");
    private static final Pattern SAFE_VERSION = Pattern.compile("[0-9]+(?:[._-][A-Za-z0-9]+){1,12}");
    private static final Pattern SHA256 = Pattern.compile("[a-f0-9]{64}");
    private static final int MAX_ENVELOPE = 100_000;
    private static final int MAX_PAYLOAD = 65_536;
    private static final long MAX_FILE = 100L * 1024 * 1024;

    public final long sequence;
    public final long issued;
    public final long expires;
    public final String version;
    public final String tag;
    public final String digest;
    public final Map<String, Asset> assets;

    public static final class Asset {
        public final String platform;
        public final String fileName;
        public final long length;
        public final String sha256;

        private Asset(String platform, String fileName, long length, String sha256) {
            this.platform = platform;
            this.fileName = fileName;
            this.length = length;
            this.sha256 = sha256;
        }
    }

    private SignedManifest(long sequence, long issued, long expires, String version, String tag,
                           String digest, Map<String, Asset> assets) {
        this.sequence = sequence;
        this.issued = issued;
        this.expires = expires;
        this.version = version;
        this.tag = tag;
        this.digest = digest;
        this.assets = Collections.unmodifiableMap(assets);
    }

    public static PublicKey publicKey(String base64X509) throws Exception {
        byte[] bytes = Base64.getDecoder().decode(base64X509);
        if (bytes.length > 128) throw new SecurityException("公钥格式过大");
        return KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(bytes));
    }

    public static SignedManifest verify(byte[] envelope, PublicKey key, String expectedKeyId) throws Exception {
        Objects.requireNonNull(key, "pinned public key");
        if (envelope.length > MAX_ENVELOPE) throw new SecurityException("发布清单超过大小限制");
        String[] lines = asciiLines(envelope, 4);
        if (!ENVELOPE.equals(lines[0]) || !lines[1].equals("kid=" + expectedKeyId)
                || !lines[2].startsWith("payload=") || !lines[3].startsWith("signature=")) {
            throw new SecurityException("发布清单信封格式/签名身份无效");
        }
        byte[] payload = decodeCanonical(lines[2].substring(8), MAX_PAYLOAD);
        byte[] signatureBytes = decodeCanonical(lines[3].substring(10), 80);
        if (signatureBytes.length != 64) throw new SecurityException("Ed25519 签名长度无效");
        Signature signature = Signature.getInstance("Ed25519");
        signature.initVerify(key);
        signature.update(DOMAIN);
        signature.update(payload);
        try {
            if (!signature.verify(signatureBytes)) throw new SecurityException("发布清单签名不匹配");
        } catch (java.security.SignatureException malformed) {
            throw new SecurityException("发布清单 Ed25519 签名编码无效", malformed);
        }
        return parse(payload);
    }

    /** For an offline release tool only; never embed a private key in the plugin or mirror. */
    public static byte[] sign(byte[] payload, PrivateKey key, String keyId) throws Exception {
        parse(payload); // Reject any ambiguous input before the publisher signs it.
        if (!keyId.matches("[A-Za-z0-9_-]{1,48}")) throw new IllegalArgumentException("密钥 ID 无效");
        Signature signer = Signature.getInstance("Ed25519");
        signer.initSign(key);
        signer.update(DOMAIN);
        signer.update(payload);
        String text = ENVELOPE + "\nkid=" + keyId + "\npayload="
            + Base64.getUrlEncoder().withoutPadding().encodeToString(payload) + "\nsignature="
            + Base64.getUrlEncoder().withoutPadding().encodeToString(signer.sign()) + "\n";
        return text.getBytes(StandardCharsets.US_ASCII);
    }

    public void requireFresh(Instant now, long minSequence) {
        long seconds = now.getEpochSecond();
        if (sequence < minSequence || issued > seconds + 300 || expires <= seconds
                || expires <= issued || expires - issued > 7 * 24 * 3600L) {
            throw new SecurityException("发布清单已过期、回滚或时间戳无效");
        }
    }

    private static SignedManifest parse(byte[] bytes) throws Exception {
        String[] lines = asciiLines(bytes, -1);
        if (lines.length < 9 || lines.length > 16 || !MANIFEST.equals(lines[0])
                || !"product=HuHoBot/PenguinAgent".equals(lines[1]) || !"channel=stable".equals(lines[2])) {
            throw new SecurityException("发布清单产品/频道或结构无效");
        }
        long sequence = decimal(lines[3], "sequence=", 1, Long.MAX_VALUE);
        long issued = decimal(lines[4], "issued=", 1, Long.MAX_VALUE);
        long expires = decimal(lines[5], "expires=", 1, Long.MAX_VALUE);
        String version = field(lines[6], "version=");
        String tag = field(lines[7], "tag=");
        if (!SAFE_VERSION.matcher(version).matches() || !tag.equals("v" + version)) {
            throw new SecurityException("签名版本或 Git 标签格式无效");
        }
        Map<String, Asset> assets = new LinkedHashMap<>();
        for (int i = 8; i < lines.length; i++) {
            String value = field(lines[i], "asset=");
            String[] parts = value.split("\\|", -1);
            if (parts.length != 4 || !("spigot".equals(parts[0]) || "proxy".equals(parts[0]))
                    || !SAFE_NAME.matcher(parts[1]).matches() || !SHA256.matcher(parts[3]).matches()) {
                throw new SecurityException("签名文件描述无效");
            }
            long length = decimal(parts[2], "", 1, MAX_FILE);
            if (assets.putIfAbsent(parts[0], new Asset(parts[0], parts[1], length, parts[3])) != null) {
                throw new SecurityException("重复的平台文件描述");
            }
        }
        if (!assets.containsKey("spigot")) throw new SecurityException("缺少 Spigot 正式插件");
        return new SignedManifest(sequence, issued, expires, version, tag,
                Digests.sha256(bytes), assets);
    }

    private static String field(String line, String prefix) {
        if (!line.startsWith(prefix)) throw new SecurityException("发布清单字段顺序无效");
        return line.substring(prefix.length());
    }

    private static long decimal(String line, String prefix, long minimum, long maximum) {
        String text = field(line, prefix);
        if (!text.matches("[1-9][0-9]{0,18}")) throw new SecurityException("清单整数格式无效");
        try {
            long value = Long.parseLong(text);
            if (value < minimum || value > maximum) throw new SecurityException("清单整数超出限制");
            return value;
        } catch (NumberFormatException e) {
            throw new SecurityException("清单整数溢出", e);
        }
    }

    private static byte[] decodeCanonical(String encoded, int maxBytes) {
        if (!encoded.matches("[A-Za-z0-9_-]{1,100000}")) throw new SecurityException("Base64URL 格式无效");
        byte[] decoded;
        try { decoded = Base64.getUrlDecoder().decode(encoded); }
        catch (IllegalArgumentException e) { throw new SecurityException("Base64URL 无效", e); }
        if (decoded.length > maxBytes || !Base64.getUrlEncoder().withoutPadding().encodeToString(decoded).equals(encoded)) {
            throw new SecurityException("非规范或过大的 Base64URL 数据");
        }
        return decoded;
    }

    private static String[] asciiLines(byte[] value, int expected) {
        if (value.length == 0 || value[value.length - 1] != '\n') throw new SecurityException("清单必须以换行结尾");
        for (byte b : value) {
            if (b != '\n' && (b < 0x20 || b > 0x7e)) throw new SecurityException("清单必须使用可见 ASCII 和 LF");
        }
        String text = new String(value, StandardCharsets.US_ASCII);
        String[] lines = text.substring(0, text.length() - 1).split("\n", -1);
        if ((expected > 0 && lines.length != expected)) throw new SecurityException("信封字段数量无效");
        for (String line : lines) if (line.isEmpty()) throw new SecurityException("清单包含空行");
        return lines;
    }
}
