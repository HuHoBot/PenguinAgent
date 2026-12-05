package agent.spigot.inventory

import org.bukkit.Bukkit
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
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import javax.imageio.ImageIO

/**
 * 「玩家信息」大卡片渲染器（QQ 命令：玩家信息 <玩家名>）。
 *
 * 与「我的绑定」同一渲染链路（皮肤/盔甲/日历），画布更大、信息更全：
 * 击杀数、死亡数、累计/今日/本周在线时长、最近击杀与死亡事件、在线日历、
 * 皮肤模型同步渲染盔甲（含纹饰 trim 与附魔光泽）。
 */
object PlayerInfoCardRenderer {
    private const val W = 760
    private const val H = 680

    private fun font(style: Int, size: Int): Font = Font(Font.SANS_SERIF, style, size)

    fun render(store: ActivityStore?, playerName: String): ByteArray? {
        val store = store ?: return null
        val online = runCatching { Bukkit.getPlayerExact(playerName) }.getOrNull()
        val uuid = online?.uniqueId?.toString()
            ?: runCatching { Bukkit.getOfflinePlayer(playerName).uniqueId.toString() }.getOrNull()
            ?: store.findUuidByName(playerName)
            ?: return null
        val snapshot = store.snapshot(uuid) ?: return null
        val playtime = store.playtimeSnapshot(uuid)
        val events = store.recentEvents(uuid, 6)

        val img = BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)

        // 背景：深海蓝渐变
        g.paint = GradientPaint(0f, 0f, Color(9, 20, 42), 0f, H.toFloat(), Color(4, 10, 22))
        g.fillRect(0, 0, W, H)
        g.paint = GradientPaint(0f, 0f, Color(30, 80, 140, 60), W.toFloat(), H.toFloat(), Color(10, 40, 90, 40))
        g.fillRect(0, 0, W, H)

        // 标题
        g.color = Color(150, 220, 250)
        g.font = font(Font.BOLD, 26)
        g.drawString("玩家信息 · $playerName", 32, 44)
        g.color = Color(120, 160, 200)
        g.font = font(Font.PLAIN, 14)
        g.drawString("Powered by HuHoBot Penguin", W - 250, 44)

        val model = try { renderPlayerModel(playerName) } catch (_: Throwable) { null }

        // ── 左区：玩家模型（含盔甲/纹饰） ──
        val cardTop = 84
        val modelCard = RoundRectangle2D.Float(28f, cardTop.toFloat(), 200f, 420f, 16f, 16f)
        g.paint = GradientPaint(28f, cardTop.toFloat(), Color(255, 255, 255, 26), 28f, (cardTop + 420).toFloat(), Color(20, 60, 110, 40))
        g.fill(modelCard)
        g.color = Color(90, 140, 200, 160)
        g.stroke = BasicStroke(1f)
        g.draw(modelCard)

        if (model != null) {
            val scaled = scale(model, 176, 352)
            g.drawImage(scaled, 40, cardTop + 30, null)
            g.color = Color(140, 200, 240)
            g.font = font(Font.PLAIN, 12)
            val status = if (online != null) "在线 · ${online.world?.name.orEmpty()}" else "离线"
            g.drawString(status, 46, cardTop + 402)
        } else {
            g.color = Color(150, 170, 200)
            g.font = font(Font.PLAIN, 14)
            g.drawString("模型渲染不可用", 60, cardTop + 200)
        }

        // ── 右区：统计网格 ──
        val gridX = 248
        val gridW = W - gridX - 28
        val gridCard = RoundRectangle2D.Float(gridX.toFloat(), cardTop.toFloat(), gridW.toFloat(), 420f, 16f, 16f)
        g.paint = GradientPaint(gridX.toFloat(), cardTop.toFloat(), Color(255, 255, 255, 24), gridX.toFloat(), (cardTop + 420).toFloat(), Color(20, 60, 110, 30))
        g.fill(gridCard)
        g.color = Color(90, 140, 200, 160)
        g.draw(gridCard)

        g.color = Color(170, 220, 250)
        g.font = font(Font.BOLD, 17)
        g.drawString("战斗与活跃统计", gridX + 18, cardTop + 34)

        fun stat(label: String, value: String, row: Int, col: Int) {
            val x = gridX + 18 + col * ((gridW - 36) / 2)
            val y = cardTop + 66 + row * 56
            g.color = Color(220, 235, 250)
            g.font = font(Font.PLAIN, 13)
            g.drawString(label, x, y)
            g.color = Color(120, 220, 250)
            g.font = font(Font.BOLD, 22)
            g.drawString(value, x, y + 30)
        }

        fun fmt(sec: Long): String {
            val h = sec / 3600; val m = (sec % 3600) / 60
            return if (h > 0) "${h}小时${m}分" else "${m}分钟"
        }

        stat("击杀数", snapshot.kills.toString(), 0, 0)
        stat("死亡数", snapshot.deaths.toString(), 0, 1)
        stat("累计在线", fmt(playtime.first), 1, 0)
        stat("今日在线", fmt(playtime.second), 1, 1)
        stat("本周在线", fmt(playtime.third), 2, 0)
        stat("累计活跃天数", "${snapshot.totalDays} 天", 2, 1)
        stat("连续活跃", "${snapshot.streakDays} 天", 3, 0)
        stat("经验等级", "Lv.${snapshot.expLevel}", 3, 1)

        // 称号/后缀
        g.color = Color(200, 220, 240)
        g.font = font(Font.PLAIN, 13)
        var tagY = cardTop + 306
        if (snapshot.title.isNotBlank()) { g.drawString("称号：${snapshot.title.take(24)}", gridX + 18, tagY); tagY += 22 }
        if (snapshot.suffix.isNotBlank()) { g.drawString("后缀：${snapshot.suffix.take(24)}", gridX + 18, tagY); tagY += 22 }
        g.drawString("本月活跃：${snapshot.monthDays} 天", gridX + 18, tagY)

        // ── 中下：最近击杀/死亡 ──
        val evTop = cardTop + 436
        val evCard = RoundRectangle2D.Float(28f, evTop.toFloat(), (W - 56).toFloat(), 108f, 16f, 16f)
        g.paint = GradientPaint(28f, evTop.toFloat(), Color(255, 255, 255, 20), 28f, (evTop + 108).toFloat(), Color(20, 60, 110, 26))
        g.fill(evCard)
        g.color = Color(90, 140, 200, 160)
        g.draw(evCard)
        g.color = Color(170, 220, 250)
        g.font = font(Font.BOLD, 15)
        g.drawString("最近战斗动态", 44, evTop + 26)
        g.font = font(Font.PLAIN, 13)
        if (events.isEmpty()) {
            g.color = Color(120, 150, 190)
            g.drawString("暂无战斗记录（安装本版本后随战斗自动累计）", 44, evTop + 52)
        } else {
            var ey = evTop + 48
            for (ev in events.take(3)) {
                val time = LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(ev.ts),
                    java.time.ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))
                g.color = if (ev.kind == "kill") Color(140, 230, 160) else Color(240, 160, 160)
                g.drawString(if (ev.kind == "kill") "⚔" else "💀", 44, ey)
                g.color = Color(210, 225, 245)
                g.drawString(ev.detail.ifBlank { if (ev.kind == "kill") "击杀" else "死亡" }, 66, ey)
                g.color = Color(120, 150, 190)
                g.drawString(time, W - 130, ey)
                ey += 20
            }
            if (events.size > 3) {
                g.color = Color(120, 150, 190)
                g.font = font(Font.PLAIN, 12)
                g.drawString("… 以及另外 ${events.size - 3} 条（仅展示最近 3 条）", 44, evTop + 100)
            }
        }

        // ── 底部：在线日历（当月） ──
        drawCalendar(g, evTop + 122, 28, YearMonth.now(), snapshot.signedDays)

        g.dispose()
        val bytes = ByteArrayOutputStream()
        ImageIO.write(img, "png", bytes) ?: return null
        return bytes.toByteArray()
    }

    private fun renderPlayerModel(playerName: String): BufferedImage? {
        val online = runCatching { Bukkit.getPlayerExact(playerName) }.getOrNull()
        val skin = runCatching {
            val uuid = online?.uniqueId ?: Bukkit.getOfflinePlayer(playerName).uniqueId
            agent.spigot.inventory.SkinFetcher.fetchSkin(playerName = playerName, uuid = uuid)
        }.getOrNull() ?: return null

        val renderer = agent.spigot.inventory.PlayerModelRenderer(192, 384)
        return if (online != null) {
            val equipment = try {
                ArmorEquipmentSet.from(online.equipment?.armorContents?.toList() ?: emptyList())
            } catch (_: Throwable) { ArmorEquipmentSet.empty() }
            val assets = runCatching { EquipmentAssetResolver() }.getOrNull()
            runCatching { renderer.render(skin, equipment, assets) }.getOrNull()
                ?: runCatching { renderer.render(skin) }.getOrNull()
        } else {
            runCatching { renderer.render(skin) }.getOrNull()
        }
    }

    private fun scale(src: BufferedImage, w: Int, h: Int): BufferedImage {
        val out = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.drawImage(src, 0, 0, w, h, null)
        g.dispose()
        return out
    }

    /** 当月在线日历（与「我的绑定」同款网格）。 */
    private fun drawCalendar(g: Graphics2D, top: Int, left: Int, month: YearMonth, signed: Set<java.time.LocalDate>) {
        val cell = 26; val gap = 3
        val card = RoundRectangle2D.Float(left.toFloat(), top.toFloat(), 704f, 52f, 16f, 16f)
        g.paint = GradientPaint(left.toFloat(), top.toFloat(), Color(255, 255, 255, 18), left.toFloat(), (top + 52).toFloat(), Color(20, 60, 110, 22))
        g.fill(card)
        g.color = Color(90, 140, 200, 140)
        g.draw(card)
        g.color = Color(170, 220, 250)
        g.font = font(Font.BOLD, 15)
        g.drawString("${month.year}年${month.monthValue}月 在线日历（共 ${signed.count { YearMonth.from(it) == month }} 天）", left + 16, top + 22)
        g.font = font(Font.PLAIN, 13)
        g.color = Color(210, 225, 245)
        val today = java.time.LocalDate.now()
        val days = (1..month.lengthOfMonth()).mapNotNull { day ->
            val d = month.atDay(day).takeIf { it in signed || it == today } ?: return@mapNotNull null
            d
        }
        val text = if (signed.any { YearMonth.from(it) == month })
            days.joinToString("  ") { d -> if (d in signed) "${d.dayOfMonth}✓" else "${d.dayOfMonth}·" }
        else "本月暂无在线记录"
        g.drawString(text.take(90), left + 16, top + 44)
    }
}
