package agentcheck

import agent.spigot.manager.ReloadGate
import java.util.ArrayDeque
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.*

/**
 * WebUI「保存更改」第一次静默失效的回归测试。
 *
 * 真实链路是：HTTP 线程把改动写进配置文件 → 请求一轮重载 → 立刻返回 200；
 * 浏览器紧接着读 /api/config，读到的还是旧的内存快照，于是页面把旧值又渲染回去。
 * 修复后 HTTP 线程必须等到“包含自己改动的那一轮”把新快照切进内存才拿到成功。
 *
 * 这里用一个双队列模拟真实的两个线程：io = 重载线程（准备文件），tick = 主线程（切快照）。
 */
class ReloadGateTest {
    private class Sim {
        val gate = ReloadGate()
        private val io = ArrayDeque<Runnable>()
        private val tick = ArrayDeque<Runnable>()
        private val busy = AtomicBoolean(false)
        private val queued = AtomicBoolean(false)

        /** 磁盘上的配置文本。 */
        var disk = "old"

        /** 内存里生效的配置文本（configManager.currentConfig()）。 */
        var active = "old"

        /** 模拟 applyWebUiConfigChanges：HTTP 线程写入磁盘后请求重载。 */
        fun saveOffThread(value: String): CompletableFuture<Boolean> {
            val waiter = CompletableFuture<Boolean>()
            io.add { disk = value; request(waiter) }
            return waiter
        }

        /** 模拟游戏内保存：主线程不等待，直接受理。 */
        fun saveOnTickThread(value: String) {
            disk = value
            request(null)
        }

        private fun request(waiter: CompletableFuture<Boolean>?) {
            waiter?.let { gate.track(gate.snapshot(), it) }
            if (!busy.compareAndSet(false, true)) {
                queued.set(true)
                return
            }
            io.add(::prepare)
        }

        private fun prepare() {
            val round = gate.markStarted()
            val snapshot = disk
            tick.add {
                active = snapshot
                gate.settle(round, true)
                finish()
            }
        }

        private fun finish() {
            busy.set(false)
            if (!queued.compareAndSet(true, false)) return
            request(null)
        }

        fun drainIo() {
            while (io.isNotEmpty()) io.removeFirst().run()
        }

        fun drainTick() {
            while (tick.isNotEmpty()) tick.removeFirst().run()
        }
    }

    @Test
    fun offThreadSaveOnlySucceedsAfterTheNewSnapshotIsActive() {
        val sim = Sim()
        val waiter = sim.saveOffThread("new")
        assertFalse(waiter.isDone, "还没重载就回复成功，浏览器会读到旧值")
        sim.drainIo()
        assertFalse(waiter.isDone, "准备阶段结束不等于生效")
        sim.drainTick()
        assertTrue(waiter.isDone)
        assertEquals(true, waiter.get())
        assertEquals("new", sim.active, "回复成功时内存快照必须已经是新值")
    }

    @Test
    fun roundThatStartedBeforeTheSaveCannotSettleIt() {
        val sim = Sim()
        sim.saveOnTickThread("A")
        sim.drainIo()          // 第一轮开始准备，读到的还是 A
        val waiter = sim.saveOffThread("B")
        sim.drainIo()          // 把 B 写进磁盘，但第一轮仍在跑，请求被合并到下一轮
        assertFalse(waiter.isDone)
        sim.drainTick()        // 第一轮生效（A），这一轮早于本次改动，不能结算它
        assertEquals("A", sim.active)
        assertFalse(waiter.isDone, "先开始的那一轮没有包含本次改动")
        sim.drainIo()          // 被合并的第二轮开始准备
        sim.drainTick()        // 第二轮生效（B）
        assertTrue(waiter.isDone)
        assertEquals(true, waiter.get())
        assertEquals("B", sim.active)
    }

    @Test
    fun shutdownReleasesPendingWaitersInsteadOfBlockingThem() {
        val sim = Sim()
        sim.saveOnTickThread("A")
        sim.drainIo()
        val waiter = sim.saveOffThread("B")
        sim.drainIo()
        assertFalse(waiter.isDone)
        sim.gate.cancelAll()
        assertTrue(waiter.isDone)
        assertEquals(false, waiter.get())
    }

    @Test
    fun failedRoundReportsFailure() {
        val gate = ReloadGate()
        val waiter = CompletableFuture<Boolean>()
        gate.track(gate.snapshot(), waiter)
        gate.settle(gate.markStarted(), false)
        assertTrue(waiter.isDone)
        assertEquals(false, waiter.get())
    }
}
