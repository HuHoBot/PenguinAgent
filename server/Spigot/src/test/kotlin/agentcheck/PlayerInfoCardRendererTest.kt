package agentcheck

import agent.spigot.inventory.ActivityStore
import agent.spigot.inventory.PlayerInfoCardRenderer
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 「玩家信息」大卡片：数据聚合（playtime/事件历史）与渲染不抛出。 */
class PlayerInfoCardRendererTest {

    @Test
    fun rendersCardWithPlaytimeAndEvents() {
        val dir = File("/tmp/pic-test").apply { mkdirs() }
        val store = ActivityStore(File(dir, "activity.db"))
        store.start()
        try {
            store.recordJoin("u-1", "Steve", 24, 0.6, "[VIP]", "战士")
            repeat(7) { store.recordKill("u-1") }
            repeat(3) { store.recordDeath("u-1") }
            store.recordKillEvent("u-1", "击杀了 Alex · ⚔ 铁剑")
            store.recordKillEvent("u-1", "击杀了 Notch · ⚔ 钻石剑（锋利 V · 抢夺 III）")
            store.recordDeathEvent("u-1", "被苦力怕炸死")
            store.recordKillEvent("u-1", "击杀了 Zombie · ⚔ 下界合金斧")
            store.recordDeathEvent("u-1", "从高处坠落")
            repeat(30) { store.flushPlaytime("u-1", 1800) } // 15 小时

            val snap = store.snapshot("u-1")
            assertNotNull(snap)
            // 写入是异步单线程的；轮询直到 playtime 可见
            var tries = 0
            var ps = store.playtimeSnapshot("u-1")
            while (tries < 200 && ps.first < 54000) { Thread.sleep(50); tries++; ps = store.playtimeSnapshot("u-1") }
            assertEquals(7, snap.kills)
            assertEquals(3, snap.deaths)
            println("[PIC] playtime total=${ps.first} today=${ps.second} week=${ps.third}")
            assertTrue(ps.first >= 54000, "累计在线时长应 ≥ 15 小时，实际 ${ps.first}s")
            assertTrue(ps.second > 0 || ps.third > 0 || ps.first > 0, "在线时长三档至少一档非零")

            val png = PlayerInfoCardRenderer.render(store, "Steve")
            assertNotNull(png, "卡片应渲染成功（Bukkit 降级路径）")
            assertTrue(png.size > 20_000, "PNG 应有实际内容（${png.size} 字节）")
            File(dir, "player-info-card.png").writeBytes(png)
        } finally {
            store.stop()
        }
    }
}
