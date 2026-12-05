package agentcheck

import agent.chatlog.ChatLogStore
import agent.render.ActivityStore
import agent.render.PlayerInfoCardRenderer
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 「玩家信息」大卡片：数据聚合（playtime/事件/聊天/彩色称号后缀）与渲染不抛出。 */
class PlayerInfoCardRendererTest {

    @Test
    fun rendersCardWithPlaytimeAndEvents() {
        val dir = File("/tmp/pic-test").apply { mkdirs() }
        File(dir, "activity.db").delete()
        File(dir, "activity.db-wal").delete()
        File(dir, "activity.db-shm").delete()
        val store = ActivityStore(File(dir, "activity.db"))
        store.start()
        try {
            // 彩色称号/后缀（§ 颜色码应被 McTextParser 正确解析为彩色分段）
            store.recordJoin("u-1", "Steve", 24, 0.6, "§6[VIP]", "§b战士")
            repeat(7) { store.recordKill("u-1") }
            repeat(3) { store.recordDeath("u-1") }
            store.recordKillEvent("u-1", "击杀了 Alex · ⚔ 铁剑")
            store.recordKillEvent("u-1", "击杀了 Notch · ⚔ 钻石剑（锋利 V · 抢夺 III · 耐久 X · 经验修补）")
            store.recordDeathEvent("u-1", "被苦力怕炸死")
            store.recordKillEvent("u-1", "击杀了 Zombie · ⚔ 下界合金斧")
            store.recordDeathEvent("u-1", "从高处坠落")
            repeat(30) { store.flushPlaytime("u-1", 1800) }

            // 聊天记录（应显示 8 条，含长消息测试截断）
            ChatLogStore.clear()
            ChatLogStore.configure(300)
            val now = System.currentTimeMillis()
            ChatLogStore.record(ChatLogStore.Entry("Steve", "Steve", "§a大家好，今晚八点开荒末影龙，来的人记得带上足够的附魔金苹果和末影珍珠！", now - 60_000))
            ChatLogStore.record(ChatLogStore.Entry("Alex", "Alex", "收到，我这就去准备 :", now - 120_000))
            ChatLogStore.record(ChatLogStore.Entry("Notch", "Notch", "服务器 TPS 很稳，刚才打凋灵全程 20.0", now - 180_000))
            ChatLogStore.record(ChatLogStore.Entry("Steve", "Steve", "§6[公告] §e周末建筑比赛报名开始了，奖品是下界合金锭×32", now - 240_000))
            ChatLogStore.record(ChatLogStore.Entry("Zombie", "僵尸", "hhhhh", now - 300_000))
            ChatLogStore.record(ChatLogStore.Entry("Steve", "Steve", "谁把我的钻石块拿走了？？", now - 360_000))
            ChatLogStore.record(ChatLogStore.Entry("Alex", "Alex", "是我拿去修信标了，抱歉抱歉", now - 420_000))
            ChatLogStore.record(ChatLogStore.Entry("Notch", "Notch", "晚上我来带队伍，大家准时上线", now - 480_000))

            var tries = 0
            var snap = store.snapshot("u-1")
            var ps = store.playtimeSnapshot("u-1")
            while (tries < 200 && ((snap?.kills ?: 0) < 7 || ps.first < 54000)) {
                Thread.sleep(50); tries++
                snap = store.snapshot("u-1"); ps = store.playtimeSnapshot("u-1")
            }
            println("[PIC] kills=${snap?.kills} deaths=${snap?.deaths} playtime=${ps.first} events=${snap?.recentEvents?.size} chats=${ChatLogStore.size()}")
            assertNotNull(snap)
            assertEquals(7, snap.kills)
            assertEquals(3, snap.deaths)
            assertTrue(ps.first >= 54000, "累计在线时长应 ≥ 15 小时，实际 ${ps.first}s")
            assertTrue(snap.recentEvents.size >= 5, "事件历史应至少 5 条")
            assertTrue(ChatLogStore.size() >= 8, "聊天记录应至少 8 条")

            // 大卡片（头像/模型走默认皮肤回退，均应可用）
            val png = PlayerInfoCardRenderer.render(store, "Steve")
            assertNotNull(png, "卡片应渲染成功")
            assertTrue(png.size > 30_000, "PNG 应有实际内容（${png.size} 字节，含模型+头像应更大）")
            File(dir, "player-info-card.png").writeBytes(png)

            // 「我的绑定」同款逻辑：仅左上标题不同
            val bind = PlayerInfoCardRenderer.render(store, PlayerInfoCardRenderer.Prepared(
                playerName = "Steve", uuid = "u-1", online = false, headImage = null, modelImage = null,
                headerTitle = "我的绑定"))
            assertNotNull(bind)
            File(dir, "bind-card.png").writeBytes(bind)
        } finally {
            store.stop()
            ChatLogStore.clear()
        }
    }
}
