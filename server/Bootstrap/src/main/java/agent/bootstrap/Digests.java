package agent.bootstrap;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.Set;

/** SHA-256 digests used for both signed manifest identities and byte-for-byte assets. */
public final class Digests {
    private static final char[] HEX = "0123456789abcdef".toCharArray();
    private Digests() { }

    public static String sha256(byte[] bytes) throws Exception {
        return hex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    public static void verify(Path file, SignedManifest.Asset asset) throws Exception {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) != asset.length) {
            throw new SecurityException("运行库不是常规文件或大小不匹配");
        }
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        long count = 0;
        try (InputStream input = java.nio.channels.Channels.newInputStream(
                Files.newByteChannel(file, Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)))) {
            byte[] buffer = new byte[65536];
            for (int n; (n = input.read(buffer)) != -1;) {
                count += n;
                if (count > asset.length) throw new SecurityException("运行库长度超出签名清单");
                digest.update(buffer, 0, n);
            }
        }
        if (count != asset.length || !hex(digest.digest()).equals(asset.sha256)) {
            throw new SecurityException("运行库 SHA-256 校验失败");
        }
    }

    static String hex(byte[] digest) {
        char[] output = new char[digest.length * 2];
        for (int i = 0; i < digest.length; i++) {
            int value = digest[i] & 0xff;
            output[2 * i] = HEX[value >>> 4];
            output[2 * i + 1] = HEX[value & 15];
        }
        return new String(output);
    }
}
