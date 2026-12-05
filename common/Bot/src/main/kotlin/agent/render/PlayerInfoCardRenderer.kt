package agent.render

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
import java.time.Instant
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.imageio.ImageIO

/**
 * 「玩家信息」卡片（QQ 命令：玩家信息 <玩家名>）—— 查在线同款 HuHo 风格。
 *
 * 纯绘制（Java2D，平台无关）：平台侧通过 [Prepared] 传入玩家数据
 * （在线状态、皮肤模型渲染图、皮肤头像），本类只负责布局与绘制。
 * 紧凑三卡布局 + 底部最近战斗（最多 5 条，含武器）+ 当月在线日历。
 */
object PlayerInfoCardRenderer {
    private const val W = 720
    private const val MARGIN = 18
    private const val CARD_GAP = 12

    private val INK = Color(35, 47, 65)
    private val MUTED = Color(96, 112, 140)
    private val TEAL = Color(27, 139, 152)
    private val GOLD = Color(220, 151, 62)
    private val KILL_GREEN = Color(24, 138, 88)
    private val DEATH_RED = Color(198, 74, 74)
    private val TIME_FMT = DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.of("Asia/Shanghai"))

    private val sharedMascot: BufferedImage? by lazy {
        runCatching {
            PlayerInfoCardRenderer::class.java.getResourceAsStream("/online/HuHo.png")?.use { input ->
                val source = ImageIO.read(input) ?: return@use null
                val img = BufferedImage(source.width, source.height, BufferedImage.TYPE_INT_ARGB)
                img.createGraphics().also { it.drawImage(source, 0, 0, null); it.dispose() }
                val pixels = (img.raster.dataBuffer as java.awt.image.DataBufferInt).data
                for (i in pixels.indices) if ((pixels[i] ushr 24) < 36) pixels[i] = pixels[i] and 0x00ffffff
                img
            }
        }.getOrNull()
    }

    /** 平台侧准备的渲染数据。 */
    data class Prepared @JvmOverloads constructor(
        val playerName: String,
        val online: Boolean,
        val headImage: BufferedImage?,
        val modelImage: BufferedImage?,
        val worldName: String = "",
        val fontFamily: String? = null,
    )

    /** 字体族名由平台注入（Prepared.fontFamily；空则用逻辑字体回退）。 */
    var fontFamily: String? = null
    fun font(style: Int, size: Int): Font =
        Font(fontFamily?.takeIf { it.isNotBlank() } ?: Font.SANS_SERIF, style, size)

    /** 便捷入口：无平台数据（模型/头像降级为占位）。 */
    fun render(store: ActivityStore?, playerName: String): ByteArray? =
        render(store, Prepared(playerName, online = false, headImage = null, modelImage = null))

    fun render(store: ActivityStore?, data: Prepared): ByteArray? {
        store ?: return null
        val playerName = data.playerName
        val uuid = runCatching { store.findUuidByName(playerName) }.getOrNull() ?: return null
        val snapshot = store.snapshot(uuid) ?: return null
        val playtime = store.playtimeSnapshot(uuid)
        val events = store.recentEvents(uuid, 5)

        val topBarH = 78
        val rowH = 300
        val eventHead = 30
        val eventRows = events.size.coerceAtMost(5)
        val eventH = if (events.isEmpty()) 56 else eventHead + eventRows * 22 + 14
        val H = topBarH + rowH + CARD_GAP + eventH + MARGIN

        val img = BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.font = font(Font.PLAIN, 14)

        // 背景：浅色渐变 + HuHo 娘立绘（右下半透明）
        g.paint = GradientPaint(0f, 0f, Color(236, 244, 252), 0f, H.toFloat(), Color(214, 231, 246))
        g.fillRect(0, 0, W, H)
        sharedMascot?.let { mascot ->
            val mh = (H * 0.92f).toInt()
            val mw = (mascot.width.toFloat() / mascot.height * mh).toInt()
            val old = g.composite
            g.composite = java.awt.AlphaComposite.SrcOver.derive(0.22f)
            g.drawImage(mascot, W - mw + 10, H - mh, mw, mh, null)
            g.composite = old
        }

        // ── 顶栏 ──
        var tx = MARGIN + 6
        val head = data.headImage
        if (head != null) {
            g.drawImage(head, MARGIN + 4, 12, null)
            tx += 66
        }
        val nameSegs = agent.text.McTextParser.parse(playerName, INK)
        val titleSegs = agent.text.McTextParser.parse(snapshot.title, TEAL)
        val suffixSegs = agent.text.McTextParser.parse(snapshot.suffix, GOLD)
        g.font = font(Font.BOLD, 22)
        var sx = tx
        sx = drawSegments(g, titleSegs, sx, 32) + 8
        sx = drawSegments(g, nameSegs, sx, 32)
        g.font = font(Font.BOLD, 15)
        drawSegments(g, suffixSegs, sx + 6, 30)
        g.font = font(Font.PLAIN, 13)
        g.color = MUTED
        val status = if (data.online) "在线 · Lv.${snapshot.expLevel}" + if (data.worldName.isNotBlank()) " · ${data.worldName}" else "" else "离线 · Lv.${snapshot.expLevel}"
        g.drawString(status, tx, 56)
        g.color = if (data.online) Color(76, 190, 120) else Color(150, 160, 175)
        g.fill(Ellipse2D.Float(tx - 12f, 45f, 8f, 8f))
        g.font = font(Font.PLAIN, 12)
        g.color = MUTED
        val now = LocalDateTime.now(ZoneId.of("Asia/Shanghai"))
        g.drawString(now.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")), W - 150, 26)
        g.drawString("Powered by HuHoBot Penguin", W - 190, 44)

        // ── 三卡并排 ──
        val rowTop = topBarH
        val cardW = (W - MARGIN * 2 - CARD_GAP * 2) / 3
        val modelW = cardW + 26

        drawCard(g, MARGIN, rowTop, modelW, rowH)
        val model = data.modelImage
        if (model != null) {
            val scaled = scale(model, modelW - 30, rowH - 64)
            g.drawImage(scaled, MARGIN + (modelW - (modelW - 30)) / 2, rowTop + 44, null)
        } else {
            g.color = MUTED
            g.font = font(Font.PLAIN, 13)
            g.drawString("模型渲染不可用", MARGIN + 40, rowTop + rowH / 2)
        }
        g.color = INK
        g.font = font(Font.BOLD, 14)
        g.drawString("玩家模型（盔甲同步）", MARGIN + 14, rowTop + 26)

        val statX = MARGIN + modelW + CARD_GAP
        drawCard(g, statX, rowTop, cardW, rowH)
        g.color = INK
        g.font = font(Font.BOLD, 14)
        g.drawString("战斗与在线统计", statX + 14, rowTop + 26)

        fun fmt(sec: Long): String {
            val h = sec / 3600; val m = (sec % 3600) / 60
            return if (h > 0) "${h}时${m}分" else "${m}分"
        }
        fun stat(label: String, value: String, row: Int, col: Int) {
            val x = statX + 14 + col * ((cardW - 28) / 2)
            val y = rowTop + 52 + row * 62
            g.color = MUTED
            g.font = font(Font.PLAIN, 12)
            g.drawString(label, x, y)
            g.color = TEAL
            g.font = font(Font.BOLD, 20)
            g.drawString(value, x, y + 24)
        }
        stat("击杀数", snapshot.kills.toString(), 0, 0)
        stat("死亡数", snapshot.deaths.toString(), 0, 1)
        stat("累计在线", fmt(playtime.first), 1, 0)
        stat("今日在线", fmt(playtime.second), 1, 1)
        stat("本周在线", fmt(playtime.third), 2, 0)
        stat("累计活跃", "${snapshot.totalDays}天", 2, 1)
        stat("连续活跃", "${snapshot.streakDays}天", 3, 0)
        stat("经验等级", "Lv.${snapshot.expLevel}", 3, 1)

        g.color = Color(200, 220, 240)
        g.font = font(Font.PLAIN, 13)
        var tagY = rowTop + 306
        if (snapshot.title.isNotBlank()) { drawSegments(g, titleSegs.take(1), gridX0(statX), tagY); tagY += 22 }
        if (snapshot.suffix.isNotBlank()) { drawSegments(g, suffixSegs.take(1), gridX0(statX), tagY); tagY += 22 }
        g.drawString("本月活跃：${snapshot.monthDays} 天", gridX0(statX), tagY)

        // ── 底部：最近战斗 ──
        val evTop = rowTop + rowH + CARD_GAP
        drawCard(g, MARGIN, evTop, W - MARGIN * 2, eventH)
        g.color = INK
        g.font = font(Font.BOLD, 14)
        g.drawString("最近战斗", MARGIN + 14, evTop + 22)
        g.font = font(Font.PLAIN, 12)
        g.color = MUTED
        g.drawString("共 ${snapshot.kills} 击杀 · ${snapshot.deaths} 死亡", W - MARGIN - 170, evTop + 22)

        if (events.isEmpty()) {
            g.color = MUTED
            g.font = font(Font.PLAIN, 13)
            g.drawString("暂无战斗记录（安装本版本后随战斗自动累计）", MARGIN + 14, evTop + 48)
        } else {
            var ey = evTop + 44
            for (ev in events.take(5)) {
                val time = LocalDateTime.ofInstant(Instant.ofEpochMilli(ev.ts), ZoneId.of("Asia/Shanghai")).format(TIME_FMT)
                if (ev.kind == "kill") {
                    g.color = KILL_GREEN
                    g.font = font(Font.BOLD, 13)
                    g.drawString("⚔", MARGIN + 12, ey)
                    drawSegments(g, agent.text.McTextParser.parse(ev.detail.ifBlank { "击杀" }, KILL_GREEN), MARGIN + 34, ey)
                } else {
                    g.color = DEATH_RED
                    g.font = font(Font.BOLD, 13)
                    g.drawString("✟", MARGIN + 12, ey)
                    drawSegments(g, agent.text.McTextParser.parse(ev.detail.ifBlank { "死亡" }, DEATH_RED), MARGIN + 34, ey)
                }
                g.color = MUTED
                g.font = font(Font.PLAIN, 12)
                g.drawString(time, W - MARGIN - 96, ey)
                ey += 22
            }
        }

        // ── 底部：当月在线日历 ──
        drawCalendar(g, evTop + 122, MARGIN, YearMonth.now(), snapshot.signedDays)

        g.dispose()
        val bytes = ByteArrayOutputStream()
        ImageIO.write(img, "png", bytes) ?: return null
        return bytes.toByteArray()
    }

    private fun gridX0(statX: Int): Int = statX + 18

    /** 颜色段绘制：返回结束 x。 */
    fun drawSegments(g: Graphics2D, segments: List<agent.text.TextSegment>, startX: Int, y: Int): Int {
        var x = startX
        for (seg in segments) {
            g.color = seg.color
            val old = g.font
            if (seg.bold) g.font = old.deriveFont(Font.BOLD)
            g.drawString(seg.text, x, y)
            x += g.fontMetrics.stringWidth(seg.text)
            g.font = old
        }
        return x
    }

    private fun drawCard(g: Graphics2D, x: Int, y: Int, w: Int, h: Int) {
        val card = RoundRectangle2D.Float(x.toFloat(), y.toFloat(), w.toFloat(), h.toFloat(), 14f, 14f)
        g.paint = GradientPaint(x.toFloat(), y.toFloat(), Color(255, 255, 255, 210), x.toFloat(), (y + h).toFloat(), Color(240, 246, 252, 170))
        g.fill(card)
        g.color = Color(179, 199, 225, 225)
        g.stroke = BasicStroke(1f)
        g.draw(card)
    }

    private fun scale(src: BufferedImage, w: Int, h: Int): BufferedImage {
        val out = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.drawImage(src, 0, 0, w, h, null)
        g.dispose()
        return out
    }

    /** 当月在线日历（紧凑单行条）。 */
    private fun drawCalendar(g: Graphics2D, top: Int, left: Int, month: YearMonth, signed: Set<java.time.LocalDate>) {
        val card = RoundRectangle2D.Float(left.toFloat(), top.toFloat(), (W - MARGIN * 2).toFloat(), 52f, 16f, 16f)
        g.paint = GradientPaint(left.toFloat(), top.toFloat(), Color(255, 255, 255, 18), left.toFloat(), (top + 52).toFloat(), Color(20, 60, 110, 22))
        g.fill(card)
        g.color = Color(90, 140, 200, 140)
        g.draw(card)
        g.color = Color(170, 220, 250)
        g.font = font(Font.BOLD, 15)
        g.drawString("${month.year}年${month.monthValue}月 在线日历（共 ${signed.count { YearMonth.from(it) == month }} 天）", left + 16, top + 22)
        g.font = font(Font.PLAIN, 13)
        g.color = Color(210, 225, 245)
        val text = if (signed.any { YearMonth.from(it) == month })
            signed.filter { YearMonth.from(it) == month }.sorted().joinToString("  ") { "${it.dayOfMonth}✓" }
        else "本月暂无在线记录"
        g.drawString(text.take(90), left + 16, top + 44)
    }
}
