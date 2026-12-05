package agent.state

/** 保留 Kotlin object 入口；QQ 群名称持久化与缓存逻辑在 Java 中实现。 */
object GroupDirectory {
    fun load() = GroupDirectoryEngine.load()

    fun save() = GroupDirectoryEngine.save()

    fun put(openId: String, name: String) = GroupDirectoryEngine.put(openId, name)

    fun markAdded(openId: String) = GroupDirectoryEngine.markAdded(openId)

    fun nameOf(openId: String): String? = GroupDirectoryEngine.nameOf(openId)

    fun snapshot(): Map<String, String> = GroupDirectoryEngine.snapshot()

    fun isStale(openId: String): Boolean = GroupDirectoryEngine.isStale(openId)

    fun knownOpenIds(): Set<String> = GroupDirectoryEngine.knownOpenIds()
}
