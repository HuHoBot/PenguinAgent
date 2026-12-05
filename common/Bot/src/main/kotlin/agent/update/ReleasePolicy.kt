package agent.update

/** 严格数字版本与 prerelease 比较；保留原 Kotlin object 的 JVM 入口。 */
object ReleasePolicy {
    fun compare(a: String, b: String): Int? = ReleasePolicyEngine.compare(a, b)

    fun needs(current: String, minimum: String, target: String): Boolean =
        ReleasePolicyEngine.needs(current, minimum, target)
}
