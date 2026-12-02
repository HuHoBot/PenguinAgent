package agent.spigot.inventory

import java.time.LocalDate
import java.time.YearMonth

/**
 * 月历网格纯计算：周一开头，自动适配每月天数与闰年。
 * 与渲染解耦，便于对闰年、月末、连击口径做单元测试。
 */
object CalendarGrid {
    enum class CellState { SIGNED, MISSED, TODAY_PENDING, FUTURE }
    data class Cell(val day:Int?,val state:CellState)

    /**
     * 生成 month 的网格（含首尾补位空格）。
     * @param signed 该月（及任意日期）已签到日期集合
     * @param today 计算基准日
     */
    fun build(month:YearMonth,signed:Set<LocalDate>,today:LocalDate):List<Cell>{
        val cells=ArrayList<Cell>()
        // DayOfWeek MONDAY=1 … SUNDAY=7；周一开头时前导空格 = value-1
        repeat(month.atDay(1).dayOfWeek.value-1){cells.add(Cell(null,CellState.FUTURE))}
        for(d in 1..month.lengthOfMonth()){
            val date=month.atDay(d)
            val state=when{
                date in signed->CellState.SIGNED
                date.isAfter(today)->CellState.FUTURE
                date==today->CellState.TODAY_PENDING
                else->CellState.MISSED
            }
            cells.add(Cell(d,state))
        }
        while(cells.size%7!=0)cells.add(Cell(null,CellState.FUTURE))
        return cells
    }

    /** 连续打卡：今天已签从今天起算，否则从昨天起算（今天还没结束不应打断连击）。 */
    fun streak(signed:Set<LocalDate>,today:LocalDate):Int{
        var day=if(today in signed)today else today.minusDays(1)
        var count=0
        while(day in signed){count++;day=day.minusDays(1)}
        return count
    }
}
