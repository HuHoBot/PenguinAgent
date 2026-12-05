package agentcheck

import agent.spigot.monitor.ReleaseFiles
import agent.spigot.monitor.ReleaseFilesEngine
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ReleaseFilesEngineTest {
    private fun jar(folder: File, name: String, descriptor: String?): File {
        val file = folder.resolve(name)
        JarOutputStream(file.outputStream()).use { output ->
            if (descriptor != null) {
                output.putNextEntry(JarEntry("plugin.yml"))
                output.write(descriptor.toByteArray(StandardCharsets.UTF_8))
                output.closeEntry()
            }
        }
        return file
    }

    @Test
    fun picksOnlyMatchingTopLevelDescriptorRegardlessOfJarFilename() {
        val folder = Files.createTempDirectory("installed-jar-selection").toFile()
        assertNull(ReleaseFiles.installedJar(folder, "HuHoBotPenguin", "2.1.0"))
        jar(folder, "wrong-name.jar", "name: OtherPlugin\nversion: '2.1.0'\n")
        jar(folder, "wrong-version.jar", "name: HuHoBotPenguin\nversion: '2.0.0'\n")
        val installed = jar(folder, "custom-name.JAR", "name: HuHoBotPenguin\nversion: '2.1.0'\n")
        val cache = folder.resolve(".paper-remapped").apply { mkdir() }
        jar(cache, "cached.jar", "name: HuHoBotPenguin\nversion: '2.1.0'\n")
        assertEquals(installed, ReleaseFiles.installedJar(folder, "HuHoBotPenguin", "2.1.0"))
        assertEquals(installed, ReleaseFilesEngine.installedJar(folder, "HuHoBotPenguin", "2.1.0"))
        jar(folder, "another-copy.jar", "name: HuHoBotPenguin\nversion: '2.1.0'\n")
        assertNull(ReleaseFiles.installedJar(folder, "HuHoBotPenguin", "2.1.0"))
    }

    @Test
    fun ignoresUnreadableAndOversizedDescriptors() {
        val folder = Files.createTempDirectory("invalid-jar-descriptors").toFile()
        folder.resolve("not-a-jar.jar").writeText("plain text")
        jar(folder, "missing-plugin.jar", null)
        jar(folder, "bad-yaml.jar", "name: [unclosed\n")
        jar(folder, "too-large.jar", "#".repeat(65_537) + "\nname: HuHoBotPenguin\nversion: '2.1.0'\n")
        assertNull(ReleaseFiles.installedJar(folder, "HuHoBotPenguin", "2.1.0"))
        val valid = jar(folder, "valid.jar", "name: HuHoBotPenguin\nversion: '2.1.0'\n")
        assertEquals(valid, ReleaseFiles.installedJar(folder, "HuHoBotPenguin", "2.1.0"))
    }
}
