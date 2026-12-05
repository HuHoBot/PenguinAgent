package agent.messaging

/**
 * QQ 群被动回复限额。保留原 Kotlin 构造器、默认参数、Pair 返回值与 TTL 常量；
 * 60 分钟窗口和并发安全的配额管理交由 Java 引擎实现。
 */
class PassiveReplyLedger(
    clock: () -> Long = { System.nanoTime() / 1_000_000L },
    maxGroups: Int = 512,
    maxMessagesPerGroup: Int = 32
) {
    companion object { const val TTL_MS = 60 * 60_000L }

    private val engine = PassiveReplyLedgerEngine(clock, maxGroups, maxMessagesPerGroup)

    @Synchronized fun note(group: String, messageId: String) = engine.note(group, messageId)

    @Synchronized fun take(group: String, maximum: Int, messageId: String? = null): Pair<String, Int>? =
        engine.take(group, maximum, messageId)

    @Synchronized fun clear() = engine.clear()
}
