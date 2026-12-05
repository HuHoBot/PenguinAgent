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
 * 「玩家信息」大卡片（QQ 命令：玩家信息 <玩家名>）。
 *
 * 布局（按设计稿）：
 *   ① 左上标题（Prepared.headerTitle，默认「玩家信息: 名字」，绑定卡传「我的绑定」）② 右上时间
 *   ③ 左大卡：头像 | 延迟 / 称号 名字(后缀) / 权限组，下方玩家模型（含穿戴盔甲，无影子）+说明小字
 *   ④ 右大卡：在线日历（年月、星期、日块、四色图例、连续/本月/累计天数）
 *      日块颜色：绿=当天上线过服务器 / 黄=今天还没上线 / 红=当天未上线过 / 深蓝=没到时间
 *   ⑤ 玩家信息卡：智能排版自适应（列位按内容测量、右侧列右对齐、进度条碰撞自动收缩、超长截断省略）
 *   ⑥ 近期击杀/死亡（时间右对齐不出卡）⑦ 近期聊天（底部留白）⑧ 底部 powered by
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
    private val DAY_YELLOW = Color(245, 197, 66)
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

    /** 平台侧准备的渲染数据。headerTitle：左上标题文字（绑定卡传「我的绑定」）。 */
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
        val headerTitle: String = "玩家信息",
        val firstPlayedMs: Long = -1,
    )

    /** 字体族名由平台注入（Prepared.fontFamily；空则用逻辑字体回退）。 */
    var fontFamily: String? = null
    fun font(style: Int, size: Int): Font =
        Font(fontFamily?.takeIf { it.isNotBlank() } ?: Font.SANS_SERIF, style, size)

    /** 便捷入口：无平台数据（模型/头像自动用默认皮肤生成）。 */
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

        // ---------- 皮肤：平台传入优先，否则默认皮肤生成（模型+头像都保证可用） ----------
        var model = data.modelImage
        var head = data.headImage
        if (model == null || head == null) {
            runCatching {
                val skin = runCatching { DefaultPlayerSkinProvider.defaultSkin(uuid, "1.21") }
                    .getOrElse { DefaultPlayerSkinProvider.defaultSkin() }
                if (model == null) model = PlayerModelRenderer(210, 340).render(skin)
                if (head == null) {
                    val face = skin.image.getSubimage(8, 8, 8, 8)
                    val img = BufferedImage(52, 52, BufferedImage.TYPE_INT_ARGB)
                    val hg = img.createGraphics()
                    hg.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR)
                    hg.drawImage(face, 0, 0, 52, 52, null); hg.dispose()
                    head = img
                }
            }.getOrNull()
        }

        // ---------- 布局预计算 ----------
        val eventRows = maxOf(events.size.coerceAtMost(5), 1)
        val chatRows = maxOf(chats.entries.size.coerceAtMost(8), 1)
        val titleH = 34
        val mainH = 408
        val infoCardH = 34 + 4 * 22 + 16
        val eventH = 34 + eventRows * 20 + 16
        val chatH = 34 + chatRows * 20 + 16
        val footerH = 24
        val H = MARGIN + titleH + mainH + CARD_GAP + infoCardH + CARD_GAP + eventH + CARD_GAP + chatH + footerH + MARGIN

        val img = BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.font = font(Font.PLAIN, 14)

        // 背景：浅色渐变 + HuHo 娘立绘（右侧半透明）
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

        // ── ① 左上标题 ② 右上时间 ──
        g.font = font(Font.BOLD, 18)
        g.color = INK
        var tx = MARGIN + 2
        g.drawString("${data.headerTitle}:", tx, y + 18)
        tx += g.fontMetrics.stringWidth("${data.headerTitle}:") + 6
        drawSegments(g, McTextParser.parse(playerName, INK), tx, y + 18)
        g.font = font(Font.PLAIN, 12)
        g.color = MUTED
        val nowText = now.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
        g.drawString(nowText, W - MARGIN - g.fontMetrics.stringWidth(nowText) - 2, y + 18)
        y += titleH

        // ── ③④ 主区两卡 ──
        val rowTop = y
        val leftW = (W - MARGIN * 2 - CARD_GAP) / 2
        val rightW = W - MARGIN * 2 - CARD_GAP - leftW

        // ③ 左大卡：头像 + 延迟/称号/名字/权限组 + 模型（加大、无影子）
        drawCard(g, MARGIN, rowTop, leftW, mainH)
        val headSize = 52
        var hx = MARGIN + 14
        val hy = rowTop + 14
        if (head != null) g.drawImage(head, hx, hy, headSize, headSize, null)
        else { g.color = Color(226, 234, 244); g.fill(RoundRectangle2D.Float(hx.toFloat(), hy.toFloat(), headSize.toFloat(), headSize.toFloat(), 8f, 8f)) }
        hx += headSize + 12
        g.font = font(Font.PLAIN, 12); g.color = MUTED
        g.drawString(when {
            data.pingMs >= 0 -> "延迟: ${data.pingMs}ms"
            data.online -> "延迟: --"
            else -> "状态: 离线"
        }, hx, hy + 12)
        // 称号（原样显示，不额外加括号） 名字(后缀)
        var sy = hy + 32
        g.font = font(Font.BOLD, 16)
        var sx = hx
        if (snapshot.title.isNotBlank()) sx = drawSegments(g, McTextParser.parse(snapshot.title, TEAL), sx, sy) + 3
        sx = drawSegments(g, McTextParser.parse(playerName, INK), sx, sy)
        if (snapshot.suffix.isNotBlank()) drawSegments(g, McTextParser.parse("(${snapshot.suffix})", GOLD), sx + 3, sy)
        g.font = font(Font.PLAIN, 12); g.color = MUTED
        g.drawString("权限组: " + data.permGroup.ifBlank { "默认" }, hx, sy + 18)
        g.color = if (data.online) Color(76, 190, 120) else Color(150, 160, 175)
        g.fill(Ellipse2D.Float((hx - 10).toFloat(), (sy + 11).toFloat(), 7f, 7f))

        val modelTop = rowTop + headSize + 24
        val modelH = mainH - headSize - 52
        if (model != null) {
            val scaled = scale(model, leftW - 44, modelH)
            g.drawImage(scaled, MARGIN + 22, modelTop, null)
        } else {
            g.color = MUTED; g.font = font(Font.PLAIN, 13)
            g.drawString("模型渲染不可用", MARGIN + leftW / 2 - 44, modelTop + modelH / 2)
        }
        g.color = Color(96, 112, 140); g.font = font(Font.PLAIN, 11)
        g.drawString("通过多种来源获取玩家的皮肤来显示其头像和生成皮肤模型", MARGIN + 14, rowTop + mainH - 12)

        // ④ 右大卡：在线日历
        val calX = MARGIN + leftW + CARD_GAP
        drawCard(g, calX, rowTop, rightW, mainH)
        val month = YearMonth.now()
        g.color = INK; g.font = font(Font.BOLD, 17)
        g.drawString("在线日历", calX + 16, rowTop + 32)
        g.font = font(Font.BOLD, 14); g.color = TEAL
        val monthText = "${month.year}年${month.monthValue}月"
        g.drawString(monthText, calX + rightW - 16 - g.fontMetrics.stringWidth(monthText), rowTop + 32)
        // 四色图例（右侧竖排）
        g.font = font(Font.PLAIN, 10)
        val legendX = calX + rightW - 100
        val legend = listOf(
            DAY_GREEN to "当天上线过服务器",
            DAY_YELLOW to "今天还没上线",
            DAY_RED to "当天未上线过",
            DAY_FUTURE to "没到时间",
        )
        legend.forEachIndexed { i, (c, t) ->
            g.color = c
            g.fill(RoundRectangle2D.Float(legendX.toFloat(), (rowTop + 50 + i * 16).toFloat(), 11f, 11f, 4f, 4f))
            g.color = MUTED
            g.drawString(t, legendX + 15, rowTop + 59 + i * 16)
        }
        // 星期表头 + 日块
        val wdNames = listOf("一", "二", "三", "四", "五", "六", "日")
        val gridLeft = calX + 16
        val gridW = rightW - 32 - 112
        val cw = gridW / 7
        g.font = font(Font.PLAIN, 12)
        for (i in wdNames.indices) {
            g.color = MUTED
            val t = wdNames[i]
            g.drawString(t, gridLeft + i * cw + cw / 2 - g.fontMetrics.stringWidth(t) / 2, rowTop + 58)
        }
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
                d == today -> DAY_YELLOW      // 今天还没上线
                else -> DAY_RED
            }
            g.fill(RoundRectangle2D.Float(x.toFloat(), (yy - 13).toFloat(), (cw - 5).toFloat(), 20f, 8f, 8f))
            g.color = Color.WHITE
            val t = day.toString()
            g.drawString(t, x + (cw - 5) / 2 - g.fontMetrics.stringWidth(t) / 2, yy + 3)
        }
        // 日历底部：连续/本月/累计（两列自适应）
        val monthDays = snapshot.signedDays.count { YearMonth.from(it) == month }
        g.font = font(Font.PLAIN, 12); g.color = INK
        val weeksUsed = (firstDow + month.lengthOfMonth() - 1) / 7 + 1
        val statsY = rowTop + 70 + weeksUsed * 26 + 10
        g.drawString("连续在线天数: ${snapshot.streakDays}", calX + 16, statsY)
        g.drawString("本月在线天数: $monthDays", calX + 16, statsY + 19)
        val totalText = "累计在线天数: ${snapshot.totalDays}"
        g.drawString(totalText, calX + rightW - g.fontMetrics.stringWidth(totalText) - 16, statsY + 19)
        // 在线时长（填充日历下方空白）
        val dividerY = statsY + 32
        g.color = Color(200, 214, 232)
        g.drawLine(calX + 16, dividerY, calX + rightW - 16, dividerY)
        g.color = INK; g.font = font(Font.PLAIN, 12)
        fun dur(sec: Long): String {
            val h = sec / 3600; val m = (sec % 3600) / 60
            return if (h >= 24) "${h / 24}天${h % 24}小时${if (m > 0) " ${m}分" else ""}" else if (h > 0) "${h}小时${m}分" else "${m}分钟"
        }
        g.drawString("今日在线时长: ${dur(snapshot.playtimeTodaySec)}", calX + 16, dividerY + 20)
        g.drawString("本周在线时长: ${dur(snapshot.playtimeWeekSec)}", calX + 16, dividerY + 40)
        val totalTime = "累计在线时长: ${dur(snapshot.playtimeTotalSec)}"
        g.drawString(totalTime, calX + rightW - g.fontMetrics.stringWidth(totalTime) - 16, dividerY + 40)

        y = rowTop + mainH + CARD_GAP

        // ── ⑤ 玩家信息卡：智能排版（列位按内容测量，右侧列右对齐，进度条自适应，超长截断） ──
        drawCard(g, MARGIN, y, W - MARGIN * 2, infoCardH)
        g.color = INK; g.font = font(Font.BOLD, 15)
        g.drawString("玩家信息", MARGIN + 16, y + 24)
        g.font = font(Font.PLAIN, 13)
        fun tw(s: String): Int = g.fontMetrics.stringWidth(s)

        val firstSeenMs = listOf(snapshot.firstSeen, data.firstPlayedMs, snapshot.installAt).firstOrNull { it > 0 } ?: 0L
        val firstSeenText = "首次进入服务器时间: " + (if (firstSeenMs > 0)
            LocalDateTime.ofInstant(Instant.ofEpochMilli(firstSeenMs), ZoneId.of("Asia/Shanghai"))
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")) else "未知")
        val weaponText = "常用武器: ${topWeapon ?: "暂无数据"}"
        val groupText = "权限组: ${data.permGroup.ifBlank { "默认" }}"
        // 列1：血量/称号/后缀/状态；列2：经验/死亡/击杀/世界；列3：右对齐（首服/武器/权限组）
        val col1x = MARGIN + 16
        val col1Max = maxOf(tw("血量: ${snapshot.health.toInt()}/${snapshot.maxHealth.toInt()}") + 18,
            tw("称号: ") + tw(snapshot.title.ifBlank { "无" }), tw("后缀: ") + tw(snapshot.suffix.ifBlank { "无" }),
            tw("当前状态: 在线"))
        val col2x = col1x + col1Max + 42
        val col3Max = maxOf(tw(firstSeenText), tw(weaponText), tw(groupText))
        val col3x = W - MARGIN - 16 - col3Max


        // 行1：❤血量 | ✦经验+进度条 | 首次进服（右对齐）
        gCurrentYLocal = y + 48
        g.color = DEATH_RED; g.font = font(Font.BOLD, 14); g.drawString("❤", col1x, gCurrentYLocal)
        g.color = INK; g.font = font(Font.PLAIN, 13)
        drawString(g, "血量: ${snapshot.health.toInt()}/${snapshot.maxHealth.toInt()}", col1x + 16)
        val expText = "经验值: Lv.${snapshot.expLevel}"
        g.color = EXP_ORANGE; g.font = font(Font.BOLD, 13); g.drawString("✦", col2x, gCurrentYLocal)
        g.color = INK; g.font = font(Font.PLAIN, 13)
        drawString(g, expText, col2x + 14)
        val barX = col2x + 14 + tw(expText) + 10
        val pct = "${(snapshot.expProgress.coerceIn(0.0, 1.0) * 100).toInt()}%"
        val pctW = g.fontMetrics.stringWidth(pct)
        val barW = (col3x - 14 - pctW - 10 - barX).coerceAtLeast(0)
        if (barW >= 56) {
            g.color = Color(210, 220, 235)
            g.fill(RoundRectangle2D.Float(barX.toFloat(), (gCurrentYLocal - 9).toFloat(), barW.toFloat(), 9f, 5f, 5f))
            g.color = EXP_ORANGE
            g.fill(RoundRectangle2D.Float(barX.toFloat(), (gCurrentYLocal - 9).toFloat(), (barW * snapshot.expProgress.coerceIn(0.0, 1.0)).toFloat(), 9f, 5f, 5f))
            g.color = MUTED; g.font = font(Font.PLAIN, 11)
            drawString(g, pct, barX + barW + 6)
            g.font = font(Font.PLAIN, 13)
        } else {
            g.color = MUTED; g.font = font(Font.PLAIN, 11)
            drawString(g, pct, col3x - tw(pct) - 20)
            g.font = font(Font.PLAIN, 13)
        }
        g.color = INK
        drawString(g, firstSeenText, col3x)

        // 行2：称号(彩色) | 死亡数 | 常用武器（右对齐）
        gCurrentYLocal = y + 70
        g.color = INK
        drawString(g, "称号: ", col1x)
        drawSegments(g, McTextParser.parse(snapshot.title.ifBlank { "无" }, INK), col1x + tw("称号: "), gCurrentYLocal)
        drawString(g, "死亡数: ${snapshot.deaths}", col2x)
        drawString(g, weaponText, col3x)

        // 行3：后缀(彩色) | 击杀玩家数 | 权限组（右对齐）
        gCurrentYLocal = y + 92
        g.color = INK
        drawString(g, "后缀: ", col1x)
        drawSegments(g, McTextParser.parse(snapshot.suffix.ifBlank { "无" }, INK), col1x + tw("后缀: "), gCurrentYLocal)
        drawString(g, "击杀玩家数: ${snapshot.kills}", col2x)
        drawString(g, groupText, col3x)

        // 行4：当前状态 | 所在世界
        gCurrentYLocal = y + 114
        g.color = INK
        drawString(g, "当前状态: " + (if (data.online) "在线" else "离线"), col1x)
        if (data.worldName.isNotBlank()) drawString(g, "所在世界: ${data.worldName}", col2x)

        y += infoCardH + CARD_GAP

        // ── ⑥ 近期击杀/死亡记录（时间右对齐不出卡） ──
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
                g.font = font(Font.PLAIN, 12)
                val timeW = g.fontMetrics.stringWidth(time)
                val timeX = W - MARGIN - timeW - 10
                if (ev.kind == "kill") {
                    g.color = KILL_GREEN; g.font = font(Font.BOLD, 13)
                    g.drawString("⚔", MARGIN + 14, ey)
                    drawFitted(g, McTextParser.parse(ev.detail.ifBlank { "击杀" }, KILL_GREEN), MARGIN + 34, ey, timeX - 14)
                } else {
                    g.color = DEATH_RED; g.font = font(Font.BOLD, 13)
                    g.drawString("✟", MARGIN + 14, ey)
                    drawFitted(g, McTextParser.parse(ev.detail.ifBlank { "死亡" }, DEATH_RED), MARGIN + 34, ey, timeX - 14)
                }
                g.color = MUTED; g.font = font(Font.PLAIN, 12)
                g.drawString(time, timeX, ey)
                ey += 20
            }
        }

        y += eventH + CARD_GAP

        // ── ⑦ 近期聊天记录（底部留白、文本不压时间） ──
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
                g.font = font(Font.PLAIN, 11)
                val timeW = g.fontMetrics.stringWidth(time)
                val timeX = W - MARGIN - timeW - 10
                g.font = font(Font.PLAIN, 13)
                g.color = INK
                // 显示名（含称号/名称/后缀颜色码）与消息体分开解析，颜色不互相污染
                val display = if (entry.display.isNotBlank()) entry.display else entry.name
                val segs = McTextParser.parse("<$display>", INK) + McTextParser.parse(" ${entry.message}", INK)
                drawFitted(g, segs, MARGIN + 14, cy, timeX - 14)
                g.color = MUTED; g.font = font(Font.PLAIN, 11)
                g.drawString(time, timeX, cy)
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

    private var gCurrentYLocal = 0
    private fun drawString(g: Graphics2D, text: String, x: Int) {
        g.drawString(text, x, gCurrentYLocal)
    }

    /** 段落绘制，超宽截断为省略号（逐段收缩）。 */
    private fun drawFitted(g: Graphics2D, segments: List<agent.text.TextSegment>, startX: Int, y: Int, maxX: Int) {
        val total = segments.sumOf { g.fontMetrics.stringWidth(it.text) }
        if (startX + total <= maxX) { drawSegments(g, segments, startX, y); return }
        // 逐字截断
        var used = 0
        val out = ArrayList<agent.text.TextSegment>()
        val budget = maxX - startX - g.fontMetrics.stringWidth("…")
        for (seg in segments) {
            val sb = StringBuilder()
            for (chc in seg.text) {
                val w = g.fontMetrics.stringWidth(chc.toString())
                if (used + w > budget) break
                sb.append(chc); used += w
            }
            if (sb.isNotEmpty()) out.add(seg.copy(text = sb.toString()))
            if (used >= budget) break
        }
        if (out.isEmpty()) return
        val last = out.removeAt(out.size - 1)
        out.add(last.copy(text = last.text + "…"))
        drawSegments(g, out, startX, y)
    }

    private fun drawCard(g: Graphics2D, x: Int, y: Int, w: Int, h: Int) {
        val card = RoundRectangle2D.Float(x.toFloat(), y.toFloat(), w.toFloat(), h.toFloat(), 14f, 14f)
        g.paint = GradientPaint(x.toFloat(), y.toFloat(), Color(255, 255, 255, 210), x.toFloat(), (y + h).toFloat(), Color(240, 246, 252, 170))
        g.fill(card)
        g.color = Color(179, 199, 225, 225)
        g.stroke = BasicStroke(1f)
        g.draw(card)
    }

    /** 等比缩放并居中（不拉伸变形）。 */
    private fun scale(src: BufferedImage, w: Int, h: Int): BufferedImage {
        val out = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        val r = minOf(w.toDouble() / src.width, h.toDouble() / src.height)
        val nw = Math.max(1, (src.width * r).toInt())
        val nh = Math.max(1, (src.height * r).toInt())
        g.drawImage(src, (w - nw) / 2, (h - nh) / 2, nw, nh, null)
        g.dispose()
        return out
    }

    /** 颜色段绘制：返回结束 x。 */
    fun drawSegments(g: Graphics2D, segments: List<agent.text.TextSegment>, startX: Int, y: Int): Int {
        var x = startX
        val oldColor = g.color
        for (seg in segments) {
            g.color = seg.color
            val old = g.font
            if (seg.bold) g.font = old.deriveFont(Font.BOLD)
            g.drawString(seg.text, x, y)
            x += g.fontMetrics.stringWidth(seg.text)
            g.font = old
        }
        g.color = oldColor
        return x
    }
}
