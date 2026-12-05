package agent.spigot.monitor

import java.io.File

/** Match the real installed JAR, not Paper's remapped classloader cache. Ambiguity fails closed. */
object ReleaseFiles {
    fun installedJar(folder: File, pluginName: String, currentVersion: String): File? =
        ReleaseFilesEngine.installedJar(folder, pluginName, currentVersion)
}
