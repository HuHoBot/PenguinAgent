package agent.state

import java.io.File

/**
 * 插件状态文件所用的受限 YAML 子集。
 *
 * Kotlin object 留作二进制兼容入口：旧插件仍可调用 SimpleYaml.INSTANCE，
 * 解析与写入逻辑均由 Java 实现，不改变存储格式和默认参数调用方式。
 */
object SimpleYaml {
    fun read(file: File): MutableMap<String, Any?> = SimpleYamlEngine.read(file)

    fun parse(text: String): MutableMap<String, Any?> = SimpleYamlEngine.parse(text)

    fun write(file: File, values: Map<String, Any?>, header: List<String> = emptyList()) =
        SimpleYamlEngine.write(file, values, header)

    fun parseScalar(value: String): Any? = SimpleYamlEngine.parseScalar(value)

    fun formatScalar(value: Any?): String = SimpleYamlEngine.formatScalar(value)
}
