package agent.spigot.inventory

import agent.render.CalendarGrid

import agent.render.PlayerSkin

import agent.render.ActivityStore

import org.bukkit.Bukkit
import java.awt.AlphaComposite
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.GradientPaint
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.Ellipse2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import javax.imageio.ImageIO

/**
 * 「我的绑定」个人卡片：皮肤头像 + 名称/称号/后缀 + 经验 + 累计击杀/死亡
 * + 本月在线日历（按当月天数自动排版，闰年自适应）+ 累计/本月/连续在线天数。
 * 亮色风格与查在线一致；所有绘制均防御式，任何一项失败不影响整卡输出。
 */
object BindingCardRenderer {
    private const val W = 760
    private const val MAX_RICH = 4
    private const val CARD_H = 258
    private const val CELL = 26
    private const val GAP = 3

    private val ink = Color(35, 47, 65)
    private val subInk = Color(88, 105, 126)
    private val signedFill = Color(46, 160, 67)
    private val missedFill = Color(255, 214, 214)
    private val missedInk = Color(163, 61, 61)
    private val todayFill = Color(255, 212, 120)
    private val todayInk = Color(140, 86, 8)
    private val futureFill = Color(236, 241, 248)
    private val futureInk = Color(160, 172, 188)

    fun render(plugin: agent.spigot.HuHoBotSpigot, playerNames: List<String>, title: String): ByteArray? {
        if (playerNames.isEmpty()) return null
        val store = plugin.activityStore
        val shown = playerNames.take(MAX_RICH)
        val height = 128 + shown.size * (CARD_H + 14) + 46 +
            if (playerNames.size > MAX_RICH) 26 else 0
        val image = BufferedImage(W, height, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            g.paint = GradientPaint(0f, 0f, Color(214, 238, 248), W.toFloat(), height.toFloat(), Color(233, 228, 246))
            g.fillRect(0, 0, W, height)
            g.color = ink
            g.font = Font(Font.SANS_SERIF, Font.BOLD, 30)
            g.drawString(title, 36, 58)
            g.font = Font(Font.SANS_SERIF, Font.PLAIN, 15)
            g.color = subInk
            val note = if (playerNames.size > MAX_RICH) "共 ${playerNames.size} 个绑定角色（图表显示前 $MAX_RICH 个）· 每天进入服务器记一次签到" else "共 ${playerNames.size} 个绑定角色 · 每天进入服务器记一次签到"
            g.drawString(note, 38, 86)
            var y = 112
            for (name in shown) {
                drawPlayerCard(g, name, store, y)
                y += CARD_H + 14
            }
            if (playerNames.size > MAX_RICH) {
                g.font = Font(Font.SANS_SERIF, Font.PLAIN, 14)
                g.color = subInk
                g.drawString("其余绑定角色：" + playerNames.drop(MAX_RICH).joinToString("、"), 38, y + 8)
                y += 26
            }
            drawLegend(g, y + 4)
            g.color = subInk
            g.font = Font(Font.SANS_SERIF, Font.PLAIN, 13)
            g.drawString("Powered by HuHoBot", 36, height - 16)
        } finally {
            g.dispose()
        }
        return ByteArrayOutputStream().use { ImageIO.write(image, "png", it); it.toByteArray() }
    }

    private fun drawLegend(g: Graphics2D, y: Int) {
        var x = 36f
        val entries = listOf(
            Triple(signedFill, Color.WHITE, "已签到"),
            Triple(missedFill, missedInk, "未签到"),
            Triple(todayFill, todayInk, "今天（尚未签到）"),
            Triple(futureFill, futureInk, "未到日期")
        )
        g.font = Font(Font.SANS_SERIF, Font.PLAIN, 12)
        for ((fill, text, label) in entries) {
            g.color = fill
            g.fill(RoundRectangle2D.Float(x, y.toFloat(), 16f, 16f, 4f, 4f))
            g.color = subInk
            g.drawString(label, x + 21f, y + 13f)
            x += 21f + g.fontMetrics.stringWidth(label) + 18f
        }
    }

    private fun drawPlayerCard(g: Graphics2D, name: String, store: ActivityStore?, y: Int) {
        // 卡片底
        val card = RoundRectangle2D.Float(28f, y.toFloat(), (W - 56).toFloat(), CARD_H.toFloat(), 16f, 16f)
        g.paint = GradientPaint(28f, y.toFloat(), Color(255, 255, 255, 200), 28f, (y + CARD_H).toFloat(), Color(226, 240, 252, 170))
        g.fill(card)
        g.color = Color(179, 199, 225)
        g.stroke = BasicStroke(1f)
        g.draw(card)

        val uuid = runCatching { Bukkit.getOfflinePlayer(name).uniqueId.toString() }.getOrNull()
        val snapshot = if (uuid != null) store?.snapshot(uuid) else null
        val online = runCatching { Bukkit.getPlayerExact(name) }.getOrNull()

        // 皮肤头像（真实皮肤优先，失败用纯色圆底）
        val head = runCatching { roundHead(SkinFetcher.fetchSkin(playerName = name), 56) }.getOrNull()
        if (head != null) g.drawImage(head, 48, y + 20, null)
        else {
            g.color = Color(125, 95, 180)
            g.fill(Ellipse2D.Float(48f, (y + 20).toFloat(), 56f, 56f))
        }

        val leftX = 118
        // 名称 + 称号/后缀
        g.color = ink
        g.font = Font(Font.SANS_SERIF, Font.BOLD, 24)
        g.drawString(name, leftX, y + 44)
        var tagX = leftX + g.fontMetrics.stringWidth(name) + 10
        g.font = Font(Font.SANS_SERIF, Font.PLAIN, 13)
        val title = snapshot?.title.orEmpty()
        val suffix = snapshot?.suffix.orEmpty()
        if (title.isNotBlank()) { g.color = Color(24, 98, 184); g.drawString(title.take(24), tagX, y + 42); tagX += g.fontMetrics.stringWidth(title.take(24)) + 8 }
        if (suffix.isNotBlank()) { g.color = Color(122, 88, 32); g.drawString(suffix.take(24), tagX, y + 42) }

        // 在线状态
        g.font = Font(Font.SANS_SERIF, Font.PLAIN, 15)
        if (online != null) {
            g.color = Color(13, 123, 77)
            g.drawString("在线 · ${online.ping}ms · ${online.world?.name.orEmpty()}", leftX, y + 68)
        } else {
            g.color = subInk
            g.drawString("离线", leftX, y + 68)
        }

        // 经验条
        val expLevel = online?.level ?: snapshot?.expLevel ?: 0
        val expProgress = online?.exp?.toDouble() ?: snapshot?.expProgress ?: 0.0
        g.color = subInk
        g.font = Font(Font.SANS_SERIF, Font.PLAIN, 12)
        g.drawString("经验 Lv.$expLevel", leftX, y + 92)
        val barX = leftX + 78
        val barW = 180
        g.color = Color(226, 232, 240)
        g.fill(RoundRectangle2D.Float(barX.toFloat(), (y + 81).toFloat(), barW.toFloat(), 10f, 5f, 5f))
        g.color = Color(63, 118, 227)
        val ratio = expProgress.coerceIn(0.0, 1.0)
        if (ratio > 0) g.fill(RoundRectangle2D.Float(barX.toFloat(), (y + 81).toFloat(), (barW * ratio).toFloat().coerceAtLeast(4f), 10f, 5f, 5f))

        // 统计
        if (snapshot != null) {
            g.font = Font(Font.SANS_SERIF, Font.PLAIN, 14)
            val installDay = java.time.Instant.ofEpochMilli(snapshot.installAt).atZone(ZoneId.systemDefault()).toLocalDate()
            val lines = listOf(
                "自 $installDay 以来累计在线 ${snapshot.totalDays} 天 · 本月 ${snapshot.monthDays} 天",
                "连续在线打卡 ${snapshot.streakDays} 天",
                "累计击杀 ${snapshot.kills} · 累计死亡 ${snapshot.deaths}"
            )
            var ly = y + 122
            for (line in lines) { g.color = ink; g.drawString(line, leftX, ly); ly += 24 }
        } else {
            g.color = subInk
            g.font = Font(Font.SANS_SERIF, Font.PLAIN, 14)
            g.drawString("统计暂不可用（安装本版本后随玩家进出自动累计）", leftX, y + 128)
        }

        // 右侧：本月在线日历
        drawCalendar(g, y + 16, 412, YearMonth.now(), snapshot?.signedDays ?: emptySet())
    }

    private fun drawCalendar(g: Graphics2D, top: Int, left: Int, month: YearMonth, signed: Set<LocalDate>) {
        val today = LocalDate.now()
        val cells = CalendarGrid.build(month, signed, today)
        val rows = cells.size / 7
        val gridW = 7 * (CELL + GAP) - GAP
        val gridH = rows * (CELL + GAP) - GAP

        // 月份标题
        g.color = ink
        g.font = Font(Font.SANS_SERIF, Font.BOLD, 15)
        g.drawString("${month.year}年${month.monthValue}月 在线日历", left, top + 14)

        // 星期表头（周一起始）
        g.font = Font(Font.SANS_SERIF, Font.PLAIN, 11)
        g.color = subInk
        val weekdays = listOf("一", "二", "三", "四", "五", "六", "日")
        for ((i, wd) in weekdays.withIndex()) {
            val cx = left + i * (CELL + GAP)
            g.drawString(wd, cx + CELL / 2 - g.fontMetrics.stringWidth(wd) / 2, top + 32)
        }

        val gridTop = top + 40
        for ((index, cell) in cells.withIndex()) {
            val day = cell.day ?: continue
            val cx = left + (index % 7) * (CELL + GAP)
            val cy = gridTop + (index / 7) * (CELL + GAP)
            val (fill, text) = when (cell.state) {
                CalendarGrid.CellState.SIGNED -> signedFill to Color.WHITE
                CalendarGrid.CellState.MISSED -> missedFill to missedInk
                CalendarGrid.CellState.TODAY_PENDING -> todayFill to todayInk
                CalendarGrid.CellState.FUTURE -> futureFill to futureInk
            }
            g.color = fill
            g.fill(RoundRectangle2D.Float(cx.toFloat(), cy.toFloat(), CELL.toFloat(), CELL.toFloat(), 6f, 6f))
            // 已签到的今天加金色描边突出
            if (cell.state == CalendarGrid.CellState.SIGNED && day == today.dayOfMonth && month == YearMonth.from(today)) {
                g.color = Color(255, 179, 0)
                g.stroke = BasicStroke(2f)
                g.draw(RoundRectangle2D.Float(cx + 1f, cy + 1f, (CELL - 2).toFloat(), (CELL - 2).toFloat(), 6f, 6f))
                g.stroke = BasicStroke(1f)
            }
            g.color = text
            g.font = Font(Font.SANS_SERIF, Font.BOLD, 12)
            val label = day.toString()
            g.drawString(label, cx + CELL / 2 - g.fontMetrics.stringWidth(label) / 2, cy + CELL / 2 + 4)
        }
        // 网格外框（与左侧信息对齐的视觉锚）
        g.color = Color(179, 199, 225)
        g.stroke = BasicStroke(1f)
        g.draw(RoundRectangle2D.Float((left - 10).toFloat(), (top - 6).toFloat(), (gridW + 20).toFloat(), (gridH + 52).toFloat(), 12f, 12f))
    }

    private fun roundHead(skin: PlayerSkin?, size: Int): java.awt.image.BufferedImage? {
        val src = skin?.image ?: return null
        // 皮肤 64x64：头在 (8,8,8,8)，放大到 size 圆形
        val face = BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB)
        val g2 = face.createGraphics()
        g2.drawImage(src, 0, 0, 8, 8, 8, 8, 16, 16, null)
        g2.dispose()
        val out = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR)
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.composite = AlphaComposite.SrcIn
            g.color = Color.WHITE
            g.fill(Ellipse2D.Float(0f, 0f, size.toFloat(), size.toFloat()))
            g.composite = AlphaComposite.SrcOver
            g.drawImage(face, 0, 0, size, size, null)
        } finally { g.dispose() }
        return out
    }
}
