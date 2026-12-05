package agent.render

import agent.text.McTextParser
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
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.imageio.ImageIO

/**
 * 「玩家信息」卡片（QQ 命令：玩家信息 <玩家名>）。
 *
 * 布局严格按设计稿：
 *   ① 左上标题「玩家信息: 名字」          ② 右上当前时间
 *   ③ 左大卡：头像 | 延迟 / [称号]名字(后缀) / 权限组，下方玩家模型（含穿戴盔甲）+说明小字
 *   ④ 右大卡：在线日历（含年月日、星期、绿/红/蓝色块、图例、连续/本月/累计天数）
 *   ⑤ 玩家信息卡：血量(像素心)/经验(图标+进度条)/称号/后缀/权限组/死亡数/击杀玩家数/常用武器/首次进服
 *   ⑥ 近期击杀/死亡记录（最多 5 条，含武器）
 *   ⑦ 近期聊天记录（最多 8 条）
 *   ⑧ 底部居中 powered by
 * 纯 Java2D 绘制，平台侧通过 [Prepared] 注入数据。
 */
object PlayerInfoCardRenderer {
    private const val W = 760
    private const val MARGIN = 18
    private const val CARD_GAP = 12

    private val INK = Color(35, 47, 65)
    private val MUTED = Color(96, 112, 140)
    private val TEAL = Color(27, 139, 152)
    private val GOLD = Color(220, 151, 62)
    private val KILL_GREEN = Color(24, 138, 88)
    private val DEATH_RED = Color(198, 74, 74)
    private val DAY_GREEN = Color(126, 217, 87)
    private val DAY_RED = Color(232, 106, 106)
    private val DAY_FUTURE = Color(74, 101, 164)
    private val EXP_ORANGE = Color(230, 180, 60)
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
        val uuid: String? = null,
        val online: Boolean,
        val headImage: BufferedImage?,
        val modelImage: BufferedImage?,
        val worldName: String = "",
        val fontFamily: String? = null,
        val pingMs: Int = -1,
        val permGroup: String = "",
    )

    /** 字体族名由平台注入（Prepared.fontFamily；空则用逻辑字体回退）。 */
    var fontFamily: String? = null
    fun font(style: Int, size: Int): Font =
        Font(fontFamily?.takeIf { it.isNotBlank() } ?: Font.SANS_SERIF, style, size)

    /** 便捷入口：无平台数据（模型/头像降级为占位）。 */
    fun render(store: ActivityStore?, playerName: String): ByteArray? =
        render(store, Prepared(playerName, uuid = null, online = false, headImage = null, modelImage = null))

    fun render(store: ActivityStore?, data: Prepared): ByteArray? {
        store ?: return null
        val playerName = data.playerName
        val uuid = data.uuid ?: runCatching { store.findUuidByName(playerName) }.getOrNull() ?: return null
        val snapshot = store.snapshot(uuid) ?: return null
        val events = store.recentEvents(uuid, 5)
        val chats = agent.chatlog.ChatLogStore.page(playerName, 1, 8, 200)
        val topWeapon = snapshot.topWeapon

        // ---------- 布局预计算（无重叠） ----------
        val eventRows = events.size.coerceAtMost(5)
        val chatRows = chats.entries.size.coerceAtMost(8)
        val titleH = 34
        val mainH = 352          // 左模型卡 / 右日历卡
        val infoCardH = 138
        val eventH = 34 + eventRows * 20 + 10
        val chatH = 34 + chatRows * 20 + 10
        val footerH = 22
        val H = MARGIN + titleH + mainH + CARD_GAP + infoCardH + CARD_GAP + eventH + CARD_GAP + chatH + footerH + MARGIN

        val img = BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.font = font(Font.PLAIN, 14)

        // 背景：浅色渐变 + HuHo 娘立绘（右侧半透明，自动排版自动适配）
        g.paint = GradientPaint(0f, 0f, Color(236, 244, 252), 0f, H.toFloat(), Color(214, 231, 246))
        g.fillRect(0, 0, W, H)
        sharedMascot?.let { mascot ->
            val mh = (H * 0.96f).toInt()
            val mw = (mascot.width.toFloat() / mascot.height * mh).toInt()
            val old = g.composite
            g.composite = java.awt.AlphaComposite.SrcOver.derive(0.18f)
            g.drawImage(mascot, W - mw + 14, H - mh, mw, mh, null)
            g.composite = old
        }

        val now = LocalDateTime.now(ZoneId.of("Asia/Shanghai"))
        var y = MARGIN

        // ── ① 左上标题「玩家信息: 名字」 ② 右上时间 ──
        g.font = font(Font.BOLD, 18)
        g.color = INK
        var tx = MARGIN + 2
        g.drawString("玩家信息:", tx, y + 18)
        tx += g.fontMetrics.stringWidth("玩家信息:") + 6
        drawSegments(g, McTextParser.parse(playerName, INK), tx, y + 18)
        g.font = font(Font.PLAIN, 12)
        g.color = MUTED
        g.drawString(now.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")), W - MARGIN - 110, y + 18)
        y += titleH

        // ── ③④ 主区两卡 ──
        val rowTop = y
        val leftW = (W - MARGIN * 2 - CARD_GAP) / 2
        val rightW = W - MARGIN * 2 - CARD_GAP - leftW

        // ③ 左大卡：头像 + 延迟/称号/名字/权限组 + 模型
        drawCard(g, MARGIN, rowTop, leftW, mainH)
        val headSize = 52
        var hx = MARGIN + 14
        val hy = rowTop + 14
        data.headImage?.let { g.drawImage(it, hx, hy, headSize, headSize, null) }
            ?: run { g.color = Color(226, 234, 244); g.fill(RoundRectangle2D.Float(hx.toFloat(), hy.toFloat(), headSize.toFloat(), headSize.toFloat(), 8f, 8f)) }
        hx += headSize + 12
        // 延迟
        g.font = font(Font.PLAIN, 12); g.color = MUTED
        g.drawString(if (data.pingMs >= 0) "延迟: ${data.pingMs}ms" else "延迟: -", hx, hy + 12)
        // [称号] 名字(后缀)
        var sy = hy + 32
        g.font = font(Font.BOLD, 16)
        var sx = hx
        if (snapshot.title.isNotBlank()) {
            sx = drawSegments(g, McTextParser.parse("[${snapshot.title}]", TEAL), sx, sy) + 2
        }
        sx = drawSegments(g, McTextParser.parse(playerName, INK), sx, sy)
        if (snapshot.suffix.isNotBlank()) {
            drawSegments(g, McTextParser.parse("(${snapshot.suffix})", GOLD), sx + 3, sy)
        }
        // 权限组
        g.font = font(Font.PLAIN, 12); g.color = MUTED
        g.drawString("权限组: " + data.permGroup.ifBlank { "默认" }, hx, sy + 18)
        // 在线状态点
        g.color = if (data.online) Color(76, 190, 120) else Color(150, 160, 175)
        g.fill(Ellipse2D.Float((hx - 10).toFloat(), (sy + 11).toFloat(), 7f, 7f))

        // 模型（平台传入优先 → 默认皮肤生成，保证可用）
        val modelTop = rowTop + headSize + 22
        val modelH = mainH - headSize - 46
        var model = data.modelImage
        if (model == null) {
            model = runCatching {
                val skin = runCatching { DefaultPlayerSkinProvider.defaultSkin(uuid, "1.21") }
                    .getOrElse { DefaultPlayerSkinProvider.defaultSkin() }
                PlayerModelRenderer(modelH - 30, modelH).render(skin)
            }.getOrNull()
        }
        if (model != null) {
            val scaled = scale(model, leftW - 56, modelH)
            g.drawImage(scaled, MARGIN + (leftW - (leftW - 56)) / 2, modelTop, null)
        } else {
            g.color = MUTED; g.font = font(Font.PLAIN, 13)
            g.drawString("模型渲染不可用", MARGIN + leftW / 2 - 44, modelTop + modelH / 2)
        }
        g.color = Color(96, 112, 140); g.font = font(Font.PLAIN, 11)
        g.drawString("通过多种来源获取玩家的皮肤来显示其头像和生成皮肤模型", MARGIN + 14, rowTop + mainH - 10)

        // ④ 右大卡：在线日历
        val calX = MARGIN + leftW + CARD_GAP
        drawCard(g, calX, rowTop, rightW, mainH)
        val month = YearMonth.now()
        g.color = INK; g.font = font(Font.BOLD, 17)
        g.drawString("在线日历", calX + 16, rowTop + 32)
        g.font = font(Font.BOLD, 14); g.color = TEAL
        g.drawString("${month.year}年${month.monthValue}月", calX + rightW - 108, rowTop + 32)
        // 图例（右侧竖排）
        g.font = font(Font.PLAIN, 11); g.color = MUTED
        val legendX = calX + rightW - 96
        val legend = listOf(
            DAY_GREEN to "当天上线过服务器",
            DAY_RED to "当天未上线过服务器",
            DAY_FUTURE to "没到时间",
        )
        legend.forEachIndexed { i, (c, t) ->
            g.color = c
            g.fill(RoundRectangle2D.Float(legendX.toFloat(), (rowTop + 52 + i * 17).toFloat(), 12f, 12f, 4f, 4f))
            g.color = MUTED
            g.drawString(t, legendX + 17, rowTop + 62 + i * 17)
        }
        // 星期表头（一~日）
        val wdNames = listOf("一", "二", "三", "四", "五", "六", "日")
        val gridLeft = calX + 16
        val gridW = rightW - 32 - 104
        val cw = gridW / 7
        g.font = font(Font.PLAIN, 12)
        for (i in wdNames.indices) {
            g.color = MUTED
            val t = wdNames[i]
            g.drawString(t, gridLeft + i * cw + cw / 2 - g.fontMetrics.stringWidth(t) / 2, rowTop + 58)
        }
        // 日块：绿=上线过 红=未上线(含今天还没上) 蓝=没到时间
        val firstDow = month.atDay(1).dayOfWeek.value - 1
        val today = LocalDate.now()
        g.font = font(Font.PLAIN, 12)
        for (day in 1..month.lengthOfMonth()) {
            val d = month.atDay(day)
            val col = (firstDow + day - 1) % 7
            val week = (firstDow + day - 1) / 7
            val x = gridLeft + col * cw
            val yy = rowTop + 70 + week * 26
            g.color = when {
                d in snapshot.signedDays -> DAY_GREEN
                d.isAfter(today) -> DAY_FUTURE
                else -> DAY_RED
            }
            g.fill(RoundRectangle2D.Float(x.toFloat(), (yy - 13).toFloat(), (cw - 5).toFloat(), 20f, 8f, 8f))
            g.color = Color.WHITE
            val t = day.toString()
            g.drawString(t, x + (cw - 5) / 2 - g.fontMetrics.stringWidth(t) / 2, yy + 3)
        }
        // 日历底部：连续/本月/累计
        val monthDays = snapshot.signedDays.count { YearMonth.from(it) == month }
        g.font = font(Font.PLAIN, 12); g.color = INK
        val weeksUsed = (firstDow + month.lengthOfMonth() - 1) / 7 + 1
        val statsY = rowTop + 70 + weeksUsed * 26 + 8
        g.drawString("连续在线天数: ${snapshot.streakDays}", calX + 16, statsY)
        g.drawString("本月在线天数: $monthDays", calX + 16, statsY + 18)
        g.drawString("累计在线天数: ${snapshot.totalDays}", calX + rightW - 128, statsY + 18)

        y = rowTop + mainH + CARD_GAP

        // ── ⑤ 玩家信息卡 ──
        drawCard(g, MARGIN, y, W - MARGIN * 2, infoCardH)
        g.color = INK; g.font = font(Font.BOLD, 15)
        g.drawString("玩家信息", MARGIN + 16, y + 24)
        val col1 = MARGIN + 16
        val col2 = MARGIN + (W - MARGIN * 2) / 3 + 20
        val col3 = MARGIN + (W - MARGIN * 2) * 2 / 3 + 16
        // 行1：血量(像素心) | 经验(图标+进度条) | 首次进服
        var iy = y + 48
        g.font = font(Font.PLAIN, 13)
        g.color = DEATH_RED; g.font = font(Font.BOLD, 14)
        g.drawString("❤", col1, iy)
        g.color = INK; g.font = font(Font.PLAIN, 13)
        g.drawString("血量: ${snapshot.health.toInt()}/${snapshot.maxHealth.toInt()}", col1 + 16, iy)
        g.color = EXP_ORANGE; g.font = font(Font.BOLD, 13)
        g.drawString("✦", col2, iy)
        g.color = INK; g.font = font(Font.PLAIN, 13)
        g.drawString("经验值: Lv.${snapshot.expLevel}", col2 + 14, iy)
        val expPct = snapshot.expProgress.coerceIn(0.0, 1.0)
        val barX = col2 + 14 + g.fontMetrics.stringWidth("经验值: Lv.${snapshot.expLevel}") + 8
        val barW = col3 - barX - 24
        g.color = Color(210, 220, 235)
        g.fill(RoundRectangle2D.Float(barX.toFloat(), (iy - 9).toFloat(), barW.toFloat(), 9f, 5f, 5f))
        g.color = EXP_ORANGE
        g.fill(RoundRectangle2D.Float(barX.toFloat(), (iy - 9).toFloat(), (barW * expPct).toFloat(), 9f, 5f, 5f))
        g.color = MUTED; g.font = font(Font.PLAIN, 11)
        g.drawString("${(expPct * 100).toInt()}%", barX + barW + 6, iy)
        g.color = INK; g.font = font(Font.PLAIN, 13)
        g.drawString("首次进入服务器时间: " + (if (snapshot.firstSeen > 0)
            LocalDateTime.ofInstant(Instant.ofEpochMilli(snapshot.firstSeen), ZoneId.of("Asia/Shanghai"))
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")) else "未知"), col3, iy)
        // 行2：称号 | 死亡数 | 常用武器
        iy += 22
        g.drawString("称号: ${snapshot.title.ifBlank { "无" }}", col1, iy)
        g.drawString("死亡数: ${snapshot.deaths}", col2, iy)
        g.drawString("常用武器: ${topWeapon ?: "暂无数据"}", col3, iy)
        // 行3：后缀 | 击杀玩家数 | 权限组
        iy += 22
        g.drawString("后缀: ${snapshot.suffix.ifBlank { "无" }}", col1, iy)
        g.drawString("击杀玩家数: ${snapshot.kills}", col2, iy)
        g.drawString("权限组: ${data.permGroup.ifBlank { "默认" }}", col3, iy)
        // 行4：在线状态 | 世界
        iy += 22
        g.drawString("当前状态: " + (if (data.online) "在线" else "离线"), col1, iy)
        if (data.worldName.isNotBlank()) g.drawString("所在世界: ${data.worldName}", col2, iy)

        y += infoCardH + CARD_GAP

        // ── ⑥ 近期击杀/死亡记录 ──
        drawCard(g, MARGIN, y, W - MARGIN * 2, eventH)
        g.color = INK; g.font = font(Font.BOLD, 14)
        g.drawString("近期击杀 / 死亡记录", MARGIN + 16, y + 22)
        if (events.isEmpty()) {
            g.color = MUTED; g.font = font(Font.PLAIN, 13)
            g.drawString("暂无战斗记录（安装本版本后随战斗自动累计）", MARGIN + 16, y + 44)
        } else {
            var ey = y + 44
            for (ev in events.take(5)) {
                val time = LocalDateTime.ofInstant(Instant.ofEpochMilli(ev.ts), ZoneId.of("Asia/Shanghai")).format(TIME_FMT)
                if (ev.kind == "kill") {
                    g.color = KILL_GREEN; g.font = font(Font.BOLD, 13)
                    g.drawString("⚔", MARGIN + 14, ey)
                    drawSegments(g, McTextParser.parse(ev.detail.ifBlank { "击杀" }, KILL_GREEN), MARGIN + 34, ey)
                } else {
                    g.color = DEATH_RED; g.font = font(Font.BOLD, 13)
                    g.drawString("✟", MARGIN + 14, ey)
                    drawSegments(g, McTextParser.parse(ev.detail.ifBlank { "死亡" }, DEATH_RED), MARGIN + 34, ey)
                }
                g.color = MUTED; g.font = font(Font.PLAIN, 12)
                g.drawString(time, W - MARGIN - 60, ey)
                ey += 20
            }
        }

        y += eventH + CARD_GAP

        // ── ⑦ 近期聊天记录 ──
        drawCard(g, MARGIN, y, W - MARGIN * 2, chatH)
        g.color = INK; g.font = font(Font.BOLD, 14)
        g.drawString("近期聊天记录", MARGIN + 16, y + 22)
        if (chats.entries.isEmpty()) {
            g.color = MUTED; g.font = font(Font.PLAIN, 13)
            g.drawString("暂无公开聊天记录", MARGIN + 16, y + 44)
        } else {
            var cy = y + 44
            for (entry in chats.entries.take(8)) {
                val time = LocalDateTime.ofInstant(Instant.ofEpochMilli(entry.at), ZoneId.of("Asia/Shanghai")).format(TIME_FMT)
                g.color = INK
                val display = if (entry.display.isNotBlank()) entry.display else entry.name
                drawSegments(g, McTextParser.parse("<$display> ${entry.message}", INK), MARGIN + 14, cy)
                g.color = MUTED; g.font = font(Font.PLAIN, 11)
                g.drawString(time, W - MARGIN - 60, cy)
                cy += 20
            }
        }

        // ── ⑧ 底部 powered by ──
        g.font = font(Font.PLAIN, 11); g.color = MUTED
        val foot = "powered by HuHoBot PenguinAgent"
        g.drawString(foot, (W - g.fontMetrics.stringWidth(foot)) / 2, H - MARGIN + 4)

        g.dispose()
        val bytes = ByteArrayOutputStream()
        ImageIO.write(img, "png", bytes) ?: return null
        return bytes.toByteArray()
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
}
