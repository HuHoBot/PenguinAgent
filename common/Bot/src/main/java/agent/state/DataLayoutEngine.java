package agent.state;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/** Moves legacy runtime data below data/ without overwriting existing state. */
public final class DataLayoutEngine {
    private static final List<String> MOVABLE = Arrays.asList(
        "command-state.ini", "command-state.properties", "permission-groups.yml", "timed-tasks.yml",
        "nicknames.dat", "installed-addons.json", "group-names.dat", "webui-password",
        "server-notify-state.properties", "online-history.json", "release-state.json", "tts-cache", "tts-voices",
        "sensitive-words", "groups", "inventory", "fonts", "modules", "engines", "logs", "backups", "Markdown", "translations", "storage.db", "storage.db-wal", "storage.db-shm", "Q&A.txt", "Q&A.txt.new",
        "bindings.json", "bindings.yml", "player-bindings.json", "pending-bindings.json", "bind-codes.json",
        "bot-state.json", "group-dirs.json", "whitelist-commands.yml", "addon-registry.json",
        "avatar-cache", "skin-cache", "chat-log.dat", "chatlog", "panel-state.json", "menu-state.json"
    );
    private static final List<String> ADDON_DATA = Arrays.asList("config", "data", "files");
    private static final List<String> SCRIPT_EXTENSIONS = Arrays.asList(".js", ".lua", ".py", ".java");

    private DataLayoutEngine() {
    }

    public static File directory(File configDirectory) {
        return configDirectory == null ? null : new File(configDirectory, "data");
    }

    public static void migrate(File configDirectory, Consumer<String> log) {
        if (configDirectory == null) {
            return;
        }
        Path root = configDirectory.toPath().toAbsolutePath().normalize();
        Path data = root.resolve("data");
        // An existing link to another tree must not become our migration destination.
        if (Files.isSymbolicLink(root) || Files.isSymbolicLink(data)) {
            log.accept("保留旧数据符号链接，未迁移插件数据目录：" + configDirectory);
            return;
        }
        try {
            Files.createDirectories(data);
        } catch (Exception error) {
            log.accept("无法创建 data/ 目录，旧数据保留：" + error.getMessage());
            return;
        }
        boolean databaseConflict = exists(root.resolve("storage.db")) && exists(data.resolve("storage.db"));
        for (String name : MOVABLE) {
            migrateOne(root, data, name, databaseConflict, log);
        }
        for (String name : ADDON_DATA) {
            migrateOne(root, data, "addons/" + name, databaseConflict, log);
        }
        migrateLooseAddons(root, log);
    }

    private static void migrateOne(Path root, Path data, String name, boolean databaseConflict, Consumer<String> log) {
        if (databaseConflict && (name.equals("storage.db-wal") || name.equals("storage.db-shm"))) {
            return;
        }
        Path old = root.resolve(name);
        Path target = data.resolve(name);
        if (hasSymlink(root, old)) {
            log.accept("保留旧数据符号链接，未递归迁移：" + old);
            return;
        }
        if (!exists(old)) {
            return;
        }
        if (hasSymlink(data, target)) {
            log.accept("data/" + name + " 含符号链接；旧数据保留，未覆盖任何一方");
            return;
        }
        // Never rename an entire directory: an undiscovered link inside it would move into data/.
        // Merge regular files instead, leaving old directories and symbolic links in place.
        if (Files.isDirectory(old, LinkOption.NOFOLLOW_LINKS)) {
            if (!exists(target)) {
                try {
                    Files.createDirectories(target);
                } catch (Exception error) {
                    log.accept("目录冲突，保留旧数据：" + old + " (" + error.getMessage() + ")");
                    return;
                }
            }
            if (Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) {
                mergeDirectoryWithoutOverwrite(old, target, log);
            } else {
                log.accept("data/" + name + " 已存在；旧文件 " + name + " 保留为备份，未覆盖任何一方");
            }
            return;
        }
        if (exists(target)) {
            log.accept("data/" + name + " 已存在；旧文件 " + name + " 保留为备份，未覆盖任何一方");
            return;
        }
        try {
            Files.createDirectories(target.getParent());
            // Without REPLACE_EXISTING, even a target created during migration is retained.
            Files.move(old, target);
            log.accept("已将旧数据迁移到 data/" + name);
        } catch (Exception error) {
            log.accept("数据迁移失败，保留原路径 " + name + "：" + error.getMessage());
        }
    }

    /** Converts old, trusted single-file addons to directories without deleting existing directories. */
    private static void migrateLooseAddons(Path root, Consumer<String> log) {
        Path addons = root.resolve("addons");
        if (hasSymlink(root, addons) || !Files.isDirectory(addons, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        File[] children = addons.toFile().listFiles();
        if (children == null) {
            return;
        }
        // Stable order also makes an invalid extension-only filename precede valid addons.
        Arrays.sort(children, (left, right) -> left.getName().compareTo(right.getName()));
        for (File file : children) {
            Path source = file.toPath();
            if (Files.isSymbolicLink(source) || file.isDirectory()) {
                continue;
            }
            String name = file.getName();
            if (name.endsWith(".metadata.yaml") || name.equals("metadata.yaml")) {
                continue;
            }
            String extension = null;
            for (String candidate : SCRIPT_EXTENSIONS) {
                if (name.toLowerCase(Locale.ROOT).endsWith(candidate)) {
                    extension = candidate;
                    break;
                }
            }
            if (extension == null) {
                continue;
            }
            // Extension matching is case-insensitive; remove the original suffix by its length.
            String base = name.substring(0, name.length() - extension.length());
            if (isBlank(base)) {
                continue;
            }
            Path dir = addons.resolve(base);
            if (exists(dir)) {
                log.accept("扩展 " + name + " 无法自动目录化：addons/" + base + "/ 已存在，请手动整理");
                continue;
            }
            try {
                Files.createDirectory(dir);
                Files.move(source, dir.resolve("main" + extension));
                Path metadata = dir.resolve("metadata.yaml");
                if (!exists(metadata)) {
                    String safe = base.replaceAll("[^A-Za-z0-9_-]", "_");
                    String text = "name: " + safe + "\nversion: '1.0.0'\nauthor: 'migrated'\ndescription: '由旧版单文件扩展自动迁移'\nentry: main" + extension + "\n";
                    Files.write(metadata, text.getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                }
                log.accept("旧版单文件扩展 " + name + " 已自动迁移为目录插件 addons/" + base + "/");
            } catch (Exception error) {
                log.accept("迁移扩展 " + name + " 失败，原文件保留：" + error.getMessage());
            }
        }
    }

    private static void mergeDirectoryWithoutOverwrite(Path old, Path target, Consumer<String> log) {
        ArrayDeque<Path> stack = new ArrayDeque<>();
        stack.add(old);
        while (!stack.isEmpty()) {
            Path current = stack.removeLast();
            File[] children = current.toFile().listFiles();
            if (children == null) {
                continue;
            }
            for (File file : children) {
                Path child = file.toPath();
                if (Files.isSymbolicLink(child)) {
                    log.accept("保留旧数据符号链接，未递归迁移：" + child);
                    continue;
                }
                Path destination = target.resolve(old.relativize(child));
                if (hasSymlink(target, destination)) {
                    log.accept("目录冲突，保留旧数据：" + child);
                    continue;
                }
                if (Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS)) {
                    try {
                        Files.createDirectories(destination);
                        stack.add(child);
                    } catch (Exception error) {
                        log.accept("目录冲突，保留旧数据：" + child);
                    }
                } else if (!exists(destination)) {
                    try {
                        Files.createDirectories(destination.getParent());
                        Files.move(child, destination);
                    } catch (Exception error) {
                        log.accept("迁移数据文件失败，旧文件保留：" + child + " (" + error.getMessage() + ")");
                    }
                } else {
                    log.accept("发现同名数据，未覆盖：" + destination);
                }
            }
        }
    }

    private static boolean exists(Path path) {
        return Files.exists(path, LinkOption.NOFOLLOW_LINKS);
    }

    private static boolean isBlank(String text) {
        for (int i = 0; i < text.length(); i++) {
            char value = text.charAt(i);
            if (!Character.isWhitespace(value) && !Character.isSpaceChar(value)) {
                return false;
            }
        }
        return true;
    }

    /** Reject links at any component between an expected tree root and a migration path. */
    private static boolean hasSymlink(Path treeRoot, Path path) {
        Path root = treeRoot.toAbsolutePath().normalize();
        Path candidate = path.toAbsolutePath().normalize();
        if (!candidate.startsWith(root)) {
            return true;
        }
        for (Path current = candidate; current != null && current.startsWith(root); current = current.getParent()) {
            if (Files.isSymbolicLink(current)) {
                return true;
            }
        }
        return false;
    }
}
