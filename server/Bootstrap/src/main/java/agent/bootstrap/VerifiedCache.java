package agent.bootstrap;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.PublicKey;
import java.util.Set;

/** Durable last-known-good signed manifest and content-addressed runtime artifacts. */
public final class VerifiedCache {
    private final Path root;
    private final Path assets;

    public VerifiedCache(Path root) throws IOException {
        this.root = root.toAbsolutePath().normalize();
        this.assets = this.root.resolve("assets");
        secureDirectory(this.root);
        secureDirectory(this.assets);
    }

    public static final class Entry {
        public final SignedManifest manifest;
        public final Path file;
        public Entry(SignedManifest manifest, Path file) { this.manifest = manifest; this.file = file; }
    }

    public Entry accepted(PublicKey key, String keyId, long minimumSequence) throws Exception {
        byte[] envelope = readFile(root.resolve("accepted.manifest"), 100_000);
        if (envelope == null) return null;
        SignedManifest manifest = SignedManifest.verify(envelope, key, keyId);
        if (manifest.sequence < minimumSequence) throw new SecurityException("本地清单低于内置最低序号");
        // One atomic, cryptographically verified file is the entire rollback checkpoint.
        return new Entry(manifest, assetPath(manifest.assets.get("spigot")));
    }

    public Entry cached(PublicKey key, String keyId, long minimumSequence) throws Exception {
        Entry entry = accepted(key, keyId, minimumSequence);
        if (entry != null) Digests.verify(entry.file, entry.manifest.assets.get("spigot"));
        // Expired metadata is allowed ONLY for an already accepted and rehashed artifact.
        return entry;
    }

    public void requireNotRollback(SignedManifest proposed, Entry current) {
        if (current == null) return;
        if (proposed.sequence < current.manifest.sequence
                || (proposed.sequence == current.manifest.sequence
                    && !proposed.digest.equals(current.manifest.digest))) {
            throw new SecurityException("镜像返回了旧发布或同序号冲突的签名清单");
        }
    }

    public Path assetPath(SignedManifest.Asset asset) {
        return assets.resolve(asset.sha256 + ".jar");
    }

    public void accept(byte[] envelope, SignedManifest manifest, Path verifiedAsset) throws Exception {
        Digests.verify(verifiedAsset, manifest.assets.get("spigot"));
        if (!verifiedAsset.toAbsolutePath().normalize().equals(assetPath(manifest.assets.get("spigot")))) {
            throw new SecurityException("缓存路径与签名文件哈希不一致");
        }
        // A single atomic replace commits the complete signed rollback checkpoint.
        atomicWrite(root.resolve("accepted.manifest"), envelope);
    }

    public Path createTemp() throws IOException {
        secureDirectory(assets);
        return Files.createTempFile(assets, "download-", ".part");
    }

    public void publish(Path temporary, SignedManifest.Asset asset) throws Exception {
        Digests.verify(temporary, asset);
        try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS)) { channel.force(true); }
        Path target = assetPath(asset);
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS) && Files.isSymbolicLink(target)) {
            throw new SecurityException("运行库目标是符号链接");
        }
        Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        Digests.verify(target, asset);
        forceDirectory(assets);
    }

    private static void atomicWrite(Path target, byte[] bytes) throws IOException {
        if (Files.isSymbolicLink(target)) throw new SecurityException("状态文件不得是符号链接");
        Path temporary = Files.createTempFile(target.getParent(), "state-", ".tmp");
        try {
            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE,
                    LinkOption.NOFOLLOW_LINKS)) {
                java.nio.ByteBuffer buffer = java.nio.ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            forceDirectory(target.getParent());
        } finally { Files.deleteIfExists(temporary); }
    }

    private static void forceDirectory(Path directory) throws IOException {
        // Linux supports fsync on directories; on platforms that do not, the atomic rename
        // still prevents loading partially written manifests (it cannot guarantee durability).
        try (FileChannel channel = FileChannel.open(directory, StandardOpenOption.READ)) {
            channel.force(true);
        } catch (java.nio.file.FileSystemException unsupported) {
            // Windows usually disallows opening a directory; the atomic replace still holds.
        }
    }

    private static byte[] readFile(Path path, int limit) throws IOException {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return null;
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) > limit) {
            throw new SecurityException("缓存文件不是受限的常规文件");
        }
        try (InputStream input = Channels.newInputStream(Files.newByteChannel(path,
                Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)))) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            for (int n; (n = input.read(buffer)) >= 0;) {
                if (output.size() + n > limit) throw new SecurityException("缓存内容超过限制");
                output.write(buffer, 0, n);
            }
            return output.toByteArray();
        }
    }

    private static void secureDirectory(Path directory) throws IOException {
        Path current = directory.toAbsolutePath().getRoot();
        for (Path segment : directory.toAbsolutePath().normalize()) {
            current = current.resolve(segment);
            if (Files.isSymbolicLink(current)) throw new SecurityException("缓存路径含符号链接");
        }
        Files.createDirectories(directory);
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new SecurityException("缓存路径不是目录");
        }
    }
}
