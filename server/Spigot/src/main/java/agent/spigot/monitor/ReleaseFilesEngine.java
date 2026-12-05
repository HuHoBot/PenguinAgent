package agent.spigot.monitor;

import org.bukkit.configuration.file.YamlConfiguration;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/** Selects exactly one installed plugin JAR by its descriptor, never by its filename or classloader cache. */
public final class ReleaseFilesEngine {
    private static final int MAX_DESCRIPTOR_BYTES = 65_536;

    private ReleaseFilesEngine() { }

    public static File installedJar(File folder, String pluginName, String currentVersion) {
        File[] files = folder.listFiles(file -> file.isFile() && isJar(file));
        if (files == null) return null;
        File match = null;
        for (File file : files) {
            if (!hasDescriptor(file, pluginName, currentVersion)) continue;
            if (match != null) return null;
            match = file;
        }
        return match;
    }

    private static boolean isJar(File file) {
        String name = file.getName();
        int dot = name.lastIndexOf('.');
        return dot >= 0 && name.substring(dot + 1).equalsIgnoreCase("jar");
    }

    private static boolean hasDescriptor(File file, String pluginName, String currentVersion) {
        try (JarFile jar = new JarFile(file)) {
            JarEntry descriptor = jar.getJarEntry("plugin.yml");
            if (descriptor == null || descriptor.getSize() > MAX_DESCRIPTOR_BYTES) return false;
            String text;
            try (InputStream input = jar.getInputStream(descriptor)) {
                byte[] buffer = new byte[8192];
                ByteArrayOutputStream content = new ByteArrayOutputStream();
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (count > MAX_DESCRIPTOR_BYTES - content.size()) return false;
                    content.write(buffer, 0, count);
                }
                text = new String(content.toByteArray(), StandardCharsets.UTF_8);
            }
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.loadFromString(text);
            return Objects.equals(yaml.getString("name"), pluginName)
                && Objects.equals(yaml.getString("version"), currentVersion);
        } catch (Exception | LinkageError invalidJar) {
            // An unreadable archive, malformed descriptor or absent Bukkit classes is not a matching plugin.
            return false;
        }
    }
}
