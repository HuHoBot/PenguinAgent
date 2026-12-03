package agentcheck

import agent.spigot.inventory.ActivityStore
import agent.spigot.inventory.CalendarGrid
import java.io.File
import java.nio.file.Files
import java.sql.DriverManager
import java.time.LocalDate
import java.time.YearMonth
import kotlin.test.*

class CalendarActivityTest {

    @Test
    fun monthGridAdaptsDayCountAndLeapYears() {
        val today = LocalDate.of(2026, 11, 30)
        // 2024 闰年：2 月 29 天；2023 平年：2 月 28 天
        val leap = CalendarGrid.build(YearMonth.of(2024, 2), emptySet(), today)
        val flat = CalendarGrid.build(YearMonth.of(2023, 2), emptySet(), today)
        assertEquals(29, leap.count { it.day != null })
        assertEquals(28, flat.count { it.day != null })
        // 周一开头：2024-02-01 是周四 → 前导 3 个空位
        assertEquals(3, leap.indexOfFirst { it.day == 1 })
        // 尾部补位到整周
        assertEquals(0, leap.size % 7)
        assertEquals(0, flat.size % 7)
    }

    @Test
    fun cellStatesDistinguishSignedMissedTodayAndFuture() {
        val today = LocalDate.of(2026, 11, 30)
        val month = YearMonth.of(2026, 11)
        val signed = setOf(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 29), today)
        val cells = CalendarGrid.build(month, signed, today)
        fun stateOf(day: Int) = cells.first { it.day == day }.state
        assertEquals(CalendarGrid.CellState.SIGNED, stateOf(1))
        assertEquals(CalendarGrid.CellState.SIGNED, stateOf(30), "今天已签到按已签到显示")
        assertEquals(CalendarGrid.CellState.MISSED, stateOf(15))
        assertNull(cells.firstOrNull { it.day == 31 }, "11 月只有 30 天")
    }

    @Test
    fun streakCountsBackwardsAndTodayWithoutSignInDoesNotBreakStreak() {
        val today = LocalDate.of(2026, 11, 30)
        // 连续 28,29 两天，今天未签 → 连击 2（今天还没结束不打断）
        assertEquals(2, CalendarGrid.streak(setOf(LocalDate.of(2026, 11, 28), LocalDate.of(2026, 11, 29)), today))
        // 今天已签 → 连击 3
        assertEquals(3, CalendarGrid.streak(setOf(LocalDate.of(2026, 11, 28), LocalDate.of(2026, 11, 29), today), today))
        // 昨天没签 → 0
        assertEquals(0, CalendarGrid.streak(setOf(LocalDate.of(2026, 11, 28)), today))
    }

    @Test
    fun activityStoreRecordsDailySignInKillsDeathsAndSnapshot() {
        val dir = Files.createTempDirectory("activity").toFile()
        val store = ActivityStore(File(dir, "activity.db"))
        try {
            store.start()
            val snap0 = store.snapshot("u-1")
            assertNotNull(snap0, "存储启动后应可读，失败原因：${store.lastStartError}")
            if (snap0 == null) return
            assertEquals(0, snap0.totalDays)
            assertTrue(snap0.installAt > 0)
            // 同一天重复进出只记一次
            store.recordJoin("u-1", "Steve", 12, 0.5, "[VIP]", "战士")
            store.recordJoin("u-1", "Steve", 12, 0.5, "[VIP]", "战士")
            store.recordKill("u-1"); store.recordKill("u-1"); store.recordKill("u-1")
            store.recordDeath("u-1")
            // 用直连 SQL 写入历史日期，验证跨月与累计口径
            DriverManager.getConnection("jdbc:sqlite:${File(dir, "activity.db").absolutePath}").use { raw ->
                // 历史日期一律取"今天之前"的相对日期，避免与今天撞车导致去重少记
                // （2026-12-03 曾因固定取本月 1/2/3 号与今天重合，totalDays 少 1 而失败）
                val today = LocalDate.now()
                val past = listOf(today.minusDays(1), today.minusDays(2), today.minusDays(3))
                for (day in past) {
                    raw.prepareStatement("INSERT OR IGNORE INTO player_days(uuid,day) VALUES(?,?)").use { st ->
                        st.setString(1, "u-1"); st.setString(2, day.toString()); st.executeUpdate()
                    }
                }
                raw.prepareStatement("INSERT OR IGNORE INTO player_days(uuid,day) VALUES(?,?)").use { st ->
                    st.setString(1, "u-1"); st.setString(2, YearMonth.now().minusMonths(1).atDay(15).toString()); st.executeUpdate()
                }
            }
            // 写入是异步单线程的；轮询直到队列里所有任务（签到+击杀+死亡）都可见
            var snap = store.snapshot("u-1")
            var tries = 0
            while (tries < 200 && ((snap?.totalDays ?: 0) < 5 || (snap?.kills ?: 0) < 3 || (snap?.deaths ?: 0) < 1)) {
                Thread.sleep(50); tries++; snap = store.snapshot("u-1")
            }
            snap = store.snapshot("u-1")!!
            assertEquals(5, snap.totalDays, "今天 1 次 + 历史 4 次")
            val expectedMonthDays = 1 + listOf(LocalDate.now().minusDays(1), LocalDate.now().minusDays(2), LocalDate.now().minusDays(3))
                .count { YearMonth.from(it) == YearMonth.now() }
            assertEquals(expectedMonthDays, snap.monthDays, "上月 1 天不计入本月")
            assertEquals(3, snap.kills)
            assertEquals(1, snap.deaths)
            assertEquals(12, snap.expLevel)
            assertEquals("[VIP]", snap.title)
            assertEquals("战士", snap.suffix)
            assertEquals(0, store.snapshot("u-2")?.totalDays, "未记录玩家应为 0 天")
        } finally {
            store.stop()
        }
    }

    @Test
    fun activityStoreDegradesGracefullyWhenNotStarted() {
        val dir = Files.createTempDirectory("activity-off").toFile()
        val store = ActivityStore(File(dir, "activity.db"))
        assertNull(store.snapshot("x"), "未启动时读取应返回 null 而非抛出")
        store.recordJoin("x", "X", 0, 0.0, "", "")
        store.stop()
    }
}
