package agent.state

import java.io.File

/**
 * 插件运行数据布局：配置文件仍在插件根目录，运行状态、缓存和可恢复数据统一放在 data/。
 * 旧版本根目录文件只在目标不存在时迁移，迁移失败则保留原文件并继续运行。
 */
object DataLayout {
    @JvmStatic
    fun directory(configDirectory: File?): File? = DataLayoutEngine.directory(configDirectory)

    @JvmStatic
    fun migrate(configDirectory: File?, log: (String) -> Unit = {}) {
        DataLayoutEngine.migrate(configDirectory) { message -> log(message) }
    }
}
