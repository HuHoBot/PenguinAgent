package agent.spigot.manager

import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicLong

/**
 * 重载轮次闸门。
 *
 * 保存类调用方（WebUI / 扫码登录）把改动写进配置文件后，必须等到“包含自己改动的这一轮重载”
 * 真正把新快照切到内存里才能回复成功；否则调用方紧接着读配置只会读到旧快照，
 * 表现为“第一次保存静默失效、要点第二次才生效”。
 *
 * 同一时间只有一轮重载在跑，中途到达的请求会被合并到下一轮，因此等待者按“轮次起点”登记：
 * 只有在该等待者之后才开始的轮次才能结算它，先开始的那一轮不行。
 */
class ReloadGate {
    private val started = AtomicLong(0)
    private val waiters = ConcurrentLinkedQueue<Entry>()

    private class Entry(val afterRound: Long, val future: CompletableFuture<Boolean>)

    /** 登记等待者时应记录的轮次起点：早于等于它的轮次不会覆盖本次改动。 */
    fun snapshot(): Long = started.get()

    /** 一轮重载真正开始准备文件，返回该轮编号；必须在重载线程上调用。 */
    fun markStarted(): Long = started.incrementAndGet()

    /** 登记等待者，[afterRound] 取自 [snapshot]。 */
    fun track(afterRound: Long, future: CompletableFuture<Boolean>) {
        waiters.add(Entry(afterRound, future))
    }

    /** 结算编号为 [round] 的轮次，只完成登记时早于该轮的等待者。 */
    fun settle(round: Long, success: Boolean) {
        val pending = generateSequence { waiters.poll() }.toList()
        for (entry in pending) {
            if (entry.afterRound < round) entry.future.complete(success) else waiters.add(entry)
        }
    }

    /** 停机或无法提交重载时一次性释放所有等待者，避免调用方白等到超时。 */
    fun cancelAll() = settle(Long.MAX_VALUE, false)
}
