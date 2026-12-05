package agent.chatlog

/** 保留原 Kotlin Entry 数据类和 object 入口；有界群聊内存缓存由 Java 实现。 */
object GroupChatLog {
    data class Entry(val name: String, val text: String, val at: Long)

    @Synchronized fun record(groupOpenId: String, name: String, text: String) =
        GroupChatLogEngine.record(groupOpenId, name, text)

    @Synchronized fun recent(groupOpenId: String, limit: Int): List<Entry> =
        GroupChatLogEngine.recent(groupOpenId, limit)

    @Synchronized fun search(groupOpenId: String, keyword: String, limit: Int): List<Entry> =
        GroupChatLogEngine.search(groupOpenId, keyword, limit)

    @Synchronized fun clear() = GroupChatLogEngine.clear()
}
