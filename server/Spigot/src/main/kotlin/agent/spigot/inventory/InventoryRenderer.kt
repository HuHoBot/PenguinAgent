package agent.spigot.inventory

import agent.render.PlayerModelRenderer

import agent.render.EquipmentAssetResolver

import agent.render.DefaultPlayerSkinProvider

import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.Damageable
import org.bukkit.inventory.meta.LeatherArmorMeta
import org.bukkit.inventory.meta.SkullMeta
import java.awt.AlphaComposite
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.GradientPaint
import java.awt.Graphics2D
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.Shape
import java.awt.geom.AffineTransform
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.logging.Level
import java.util.logging.Logger
import javax.imageio.ImageIO
import kotlin.math.ceil
import kotlin.math.max

/**
 * Agent 内置背包渲染管线。
 *
 * Faithful 只负责物品纹理；背景、圆角遮罩、格子卡片和人物预览均由程序独立合成。
 * 用户壁纸始终位于最底层，不会影响物品格子和人物模型的可读性。
 */
object InventoryRenderer {

    /** 统一走 FontManager：内置字体优先，无系统中文时也能正确渲染（issue #37）。 */
    private val uiFontFamily get() = agent.spigot.manager.FontManager.chooseFont("")
    private val logger = Logger.getLogger("InventoryRenderer")

    private const val RESOURCE_ROOT = "inventory/faithful32x"
    private const val MAX_BACKGROUND_BYTES = 16L * 1024L * 1024L
    private const val MAX_BACKGROUND_PIXELS = 32L * 1024L * 1024L

    private const val INVENTORY_WIDTH = 1359
    private const val INVENTORY_HEIGHT = 1017
    private const val SLOT_SIZE = 104
    private const val ITEM_SIZE = 96
    private const val STORAGE_X = 151
    private const val STORAGE_Y = 485
    private const val STORAGE_STEP_X = 119
    private const val STORAGE_STEP_Y = 114
    private const val HOTBAR_Y = 861
    private const val PREVIEW_X = 537
    private const val PREVIEW_Y = 80
    private const val PREVIEW_WIDTH = 272
    private const val PREVIEW_HEIGHT = 373

    private const val ENDER_WIDTH = 1620
    private const val ENDER_HEIGHT = 694
    private const val ENDER_SLOT_SIZE = 128
    private const val ENDER_ITEM_SIZE = 112
    private const val ENDER_X = 175
    private const val ENDER_Y = 138
    private const val ENDER_STEP_X = 143
    private const val ENDER_STEP_Y = 149

    private val armorPositions = mapOf(
        "head" to Rectangle(399, 143, SLOT_SIZE, SLOT_SIZE),
        "chest" to Rectangle(399, 286, SLOT_SIZE, SLOT_SIZE),
        "legs" to Rectangle(844, 143, SLOT_SIZE, SLOT_SIZE),
        "feet" to Rectangle(844, 286, SLOT_SIZE, SLOT_SIZE)
    )
    private val offhandPosition = Rectangle(210, 221, SLOT_SIZE, SLOT_SIZE)

    private val cardFill = Color(244, 247, 249, 42)
    private val playerFill = Color(244, 247, 249, 48)
    private val cardEdge = Color(255, 255, 255, 78)
    private val cardInnerEdge = Color(35, 51, 64, 26)

    @Volatile private var inventoryBackground: BufferedImage? = null
    @Volatile private var enderChestBackground: BufferedImage? = null
    @Volatile private var backgroundSignature: List<Any>? = null
    internal val backgroundPreparations = java.util.concurrent.atomic.AtomicInteger()

    private val textureCache = ConcurrentHashMap<String, BufferedImage>()
    private val playerHeadCache = ConcurrentHashMap<String, BufferedImage>()
    private var fallbackTexture: BufferedImage? = null
    private val playerModelRenderer by lazy { PlayerModelRenderer(PREVIEW_WIDTH, PREVIEW_HEIGHT) }
    private val equipmentAssets by lazy { EquipmentAssetResolver() }

    /**
     * 需要生物群系染色的贴图（键为资源文件名，不含扩展名，值为 0xRRGGBB）。
     *
     * 原版里这些贴图是灰度图，运行时靠生物群系颜色染成绿色；本地渲染没有群系上下文，
     * 按平原配色固定染色。不染的话草方块顶面是一块灰白色，看起来就像覆雪草方块（#32），
     * 树叶、草丛同理发灰。只列确定需要染色的贴图，浅色系方块（铁块、雪等）不受影响。
     */
    private val textureTints: Map<String, Int> = mapOf(
        // 草方块顶面：平原草色
        "grass_block_top" to 0x91BD59,
        // 树叶：除白桦、云杉在原版里是固定色外，其余统一用平原树叶色
        "oak_leaves" to 0x77AB2F,
        "jungle_leaves" to 0x77AB2F,
        "acacia_leaves" to 0x77AB2F,
        "dark_oak_leaves" to 0x77AB2F,
        "mangrove_leaves" to 0x77AB2F,
        "birch_leaves" to 0x80A755,
        "spruce_leaves" to 0x619961,
        // 草丛类：与草方块同色
        "short_grass" to 0x91BD59,
        "fern" to 0x91BD59,
        "tall_grass_top" to 0x91BD59,
        "tall_grass_bottom" to 0x91BD59,
        "large_fern_top" to 0x91BD59,
        "large_fern_bottom" to 0x91BD59,
        // 藤蔓：树叶色
        "vine" to 0x77AB2F,
        // 睡莲：原版固定色
        "lily_pad" to 0x71C35C
    )

    /**
     * generated-icons 里仍是灰度的平面物品图标（键为物品名）。树叶、草方块等方块模型图标
     * 烘焙时已经染好色，不能再染一次，所以不复用 [textureTints]。
     */
    private val generatedIconTints: Map<String, Int> = mapOf(
        "short_grass" to 0x91BD59,
        "fern" to 0x91BD59,
        "tall_grass" to 0x91BD59,
        "large_fern" to 0x91BD59,
        "vine" to 0x77AB2F,
        "lily_pad" to 0x71C35C
    )

    /** 初始化默认壁纸或用户壁纸，并预先合成所有强制遮罩。 */
    fun init(
        dataFolder: File,
        customEnabled: Boolean = false,
        inventoryFile: String = "inventory.png",
        enderChestFile: String = "",
        fit: String = "cover",
        texturePack: String = ""
    ) {
        fun stamp(name: String): List<Any> {
            val file = File(File(dataFolder, "inventory/backgrounds"), name)
            return listOf(name, file.lastModified(), file.length())
        }
        val signature = listOf(dataFolder.absolutePath, customEnabled, fit) +
            (if (customEnabled) stamp(inventoryFile) + stamp(enderChestFile) else emptyList())
        if (backgroundSignature == signature && inventoryBackground != null && enderChestBackground != null) return
        if (System.getProperty("java.awt.headless") == null) {
            System.setProperty("java.awt.headless", "true")
        }
        customTextureDir = File(dataFolder, "inventory-textures")
        selectedPack = texturePack
        packStamp = -1
        textureCache.clear()
        customTextureCache.clear()
        playerHeadCache.clear()
        ItemVariantIcons.clearCache()
        fallbackTexture = loadResource("$RESOURCE_ROOT/fallback/unknown.png")

        val normalizedFit = fit.trim().lowercase().takeIf { it == "cover" || it == "stretch" }
            ?: run {
                logger.warning("inventory.render.custom-background.fit 只能是 cover 或 stretch，已使用 cover")
                "cover"
            }
        val defaultInventory = loadResource("$RESOURCE_ROOT/default-wallpaper.png")
            ?: solidWallpaper()

        var inventoryWallpaper = defaultInventory
        var enderWallpaper = defaultInventory
        if (customEnabled) {
            val directory = File(dataFolder, "inventory/backgrounds")
            if (!directory.exists() && !directory.mkdirs()) {
                logger.warning("无法创建自定义背包底图目录: ${directory.absolutePath}")
            }
            inventoryWallpaper = loadCustomWallpaper(directory, inventoryFile) ?: defaultInventory
            enderWallpaper = if (enderChestFile.isBlank()) {
                inventoryWallpaper
            } else {
                loadCustomWallpaper(directory, enderChestFile) ?: defaultInventory
            }
        }

        val nextInventory = composeInventoryBackground(inventoryWallpaper, normalizedFit)
        val nextEnderChest = composeEnderChestBackground(enderWallpaper, normalizedFit)
        inventoryBackground = nextInventory
        enderChestBackground = nextEnderChest
        backgroundSignature = signature
        backgroundPreparations.incrementAndGet()
    }

    fun render(snapshot: InventorySnapshot): ByteArray? {
        val background = inventoryBackground ?: return null
        val canvas = copyImage(background)
        val graphics = canvas.createGraphics()
        try {
            configureItemGraphics(graphics)
            drawPlayerPreview(graphics, snapshot)

            drawSlot(graphics, snapshot.armor.getOrNull(0), armorPositions.getValue("head"), ITEM_SIZE)
            drawSlot(graphics, snapshot.armor.getOrNull(1), armorPositions.getValue("chest"), ITEM_SIZE)
            drawSlot(graphics, snapshot.armor.getOrNull(2), armorPositions.getValue("legs"), ITEM_SIZE)
            drawSlot(graphics, snapshot.armor.getOrNull(3), armorPositions.getValue("feet"), ITEM_SIZE)
            drawSlot(graphics, snapshot.offhand, offhandPosition, ITEM_SIZE)

            val storage = snapshot.storage
            for (index in 9 until 36) {
                val normalized = index - 9
                val bounds = Rectangle(
                    STORAGE_X + normalized % 9 * STORAGE_STEP_X,
                    STORAGE_Y + normalized / 9 * STORAGE_STEP_Y,
                    SLOT_SIZE,
                    SLOT_SIZE
                )
                drawSlot(graphics, storage.getOrNull(index), bounds, ITEM_SIZE)
            }
            for (index in 0 until 9) {
                val bounds = Rectangle(
                    STORAGE_X + index * STORAGE_STEP_X,
                    HOTBAR_Y,
                    SLOT_SIZE,
                    SLOT_SIZE
                )
                drawSlot(graphics, storage.getOrNull(index), bounds, ITEM_SIZE)
            }
        } finally {
            graphics.dispose()
        }
        return encode(canvas)
    }

    /** Render a single slot as a compact, self-contained item card for administrator queries. */
    /** 读取潜影盒与收纳袋内的物品；其它物品返回空列表。 */
    private fun containerContents(meta: org.bukkit.inventory.meta.ItemMeta?): List<ItemStack> {
        if (meta == null) return emptyList()
        return runCatching {
            if (meta is org.bukkit.inventory.meta.BlockStateMeta) {
                val state = meta.blockState
                if (state is org.bukkit.block.ShulkerBox) {
                    return@runCatching state.inventory.contents.filterNotNull().filter { !it.type.isAir }
                }
            }
            // 收纳袋在较新版本才有 BundleMeta，用反射兼容旧 API。
            val isBundle = meta.javaClass.methods.firstOrNull { it.name == "isBundle" && it.parameterCount == 0 }
                ?.invoke(meta) as? Boolean
            if (isBundle == true) {
                val items = meta.javaClass.methods.firstOrNull { it.name == "getItems" && it.parameterCount == 0 }
                    ?.invoke(meta) as? Array<*>
                return@runCatching items?.filterIsInstance<ItemStack>()?.filter { !it.type.isAir }.orEmpty()
            }
            emptyList()
        }.getOrDefault(emptyList())
    }

    private val ENCHANT_CN = mapOf(
        "protection" to "保护", "fire_protection" to "火焰保护", "feather_falling" to "摔落保护",
        "blast_protection" to "爆炸保护", "projectile_protection" to "弹射物保护",
        "respiration" to "水下呼吸", "aqua_affinity" to "水下速掘", "thorns" to "荆棘",
        "depth_strider" to "深海探索者", "frost_walker" to "冰霜行者", "soul_speed" to "灵魂疾行",
        "swift_sneak" to "迅捷潜行", "sharpness" to "锋利", "smite" to "亡灵杀手",
        "bane_of_arthropods" to "节肢杀手", "knockback" to "击退", "fire_aspect" to "火焰附加",
        "looting" to "抢夺", "sweeping" to "横扫之刃", "efficiency" to "效率",
        "silk_touch" to "精准采集", "unbreaking" to "耐久", "fortune" to "时运",
        "power" to "力量", "punch" to "冲击", "flame" to "火矢", "infinity" to "无限",
        "luck_of_the_sea" to "海之眷顾", "lure" to "饵钓", "loyalty" to "忠诚",
        "impaling" to "穿刺", "riptide" to "激流", "channeling" to "引雷",
        "multishot" to "多重射击", "quick_charge" to "快速装填", "piercing" to "穿透",
        "mending" to "经验修补", "vanishing_curse" to "绑定诅咒", "binding_curse" to "消失诅咒"
    )

    private fun roman(level: Int): String = when (level) {
        1 -> "I"; 2 -> "II"; 3 -> "III"; 4 -> "IV"; 5 -> "V"
        6 -> "VI"; 7 -> "VII"; 8 -> "VIII"; 9 -> "IX"; 10 -> "X"
        else -> level.toString()
    }

    private fun durabilityText(item: ItemStack): String {
        val max = item.type.maxDurability.toInt()
        if (max <= 0) return "无"
        val damage = (item.itemMeta as? org.bukkit.inventory.meta.Damageable)?.damage ?: 0
        return "${max - damage}/$max"
    }

    fun renderSingleItem(snapshot: InventorySnapshot, item: ItemStack, slot: Int, enderChest: Boolean): ByteArray? {
        if (item.type.isAir || item.amount <= 0) return null
        val image = BufferedImage(960, 620, BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.paint = GradientPaint(0f, 0f, Color(244, 249, 253), 960f, 620f, Color(233, 240, 252))
            g.fillRect(0, 0, 960, 620)
            g.color = Color(38, 54, 76)
            g.font = agent.spigot.manager.FontManager.font(uiFontFamily, Font.BOLD, 30)
            g.drawString(if (enderChest) "末影箱槽位 $slot" else "背包槽位 $slot", 44, 54)
            val texture = getTexture(item) ?: fallbackTexture
            if (texture != null) {
                g.drawImage(texture, 54, 104, 240, 240, null)
                if (item.enchantments.isNotEmpty()) {
                    g.color = Color(154, 111, 255, 190)
                    g.stroke = BasicStroke(6f)
                    g.drawRoundRect(54, 104, 240, 240, 24, 24)
                }
            }
            g.color = Color(38, 54, 76)
            g.font = agent.spigot.manager.FontManager.font(uiFontFamily, Font.BOLD, 28)
            val meta = item.itemMeta
            val name = if (meta?.hasDisplayName() == true) meta.displayName ?: "" else item.type.name.lowercase().replace('_', ' ')
            // 名称与 lore 保留 Minecraft 颜色（§ 码/§x 十六进制/新版 JSON 组件），并展开 {player}/{server}/{online}/{time} 与外部变量（如 PlaceholderAPI）
            val offlinePlayer = Bukkit.getPlayerExact(snapshot.playerName) == null
            drawColored(g, expandVariables(flattenComponent(name), snapshot, offlinePlayer), 350, 136, agent.spigot.manager.FontManager.font(uiFontFamily, Font.BOLD, 28), Color(38, 54, 76))
            g.font = agent.spigot.manager.FontManager.font(uiFontFamily, Font.PLAIN, 22)
            g.color = Color(38, 54, 76)
            g.drawString("数量：${item.amount}    耐久：${durabilityText(item)}", 350, 178)
            var y = 222
            meta?.lore?.take(8)?.forEach { line ->
                drawColored(g, expandVariables(flattenComponent(line), snapshot, offlinePlayer).take(60), 350, y, agent.spigot.manager.FontManager.font(uiFontFamily, Font.PLAIN, 22), Color(58, 74, 96))
                y += 28
            }
            if (meta?.hasEnchants() == true) {
                y += 8
                g.drawString("附魔：", 350, y); y += 28
                for ((enchantment, level) in meta.enchants.entries.take(8)) {
                    val key = enchantment.key.key
                    val label = ENCHANT_CN[key] ?: key
                    g.drawString("• $label ${roman(level)}", 370, y); y += 26
                }
            }
            val contents = containerContents(meta)
            if (contents.isNotEmpty()) {
                y += 6
                g.drawString("内容物（${contents.size} 件）：", 350, y); y += 26
                contents.take(6).forEach { inside ->
                    val insideName = inside.itemMeta?.takeIf { m -> m.hasDisplayName() }?.displayName
                        ?: inside.type.name.lowercase().replace('_', ' ')
                    g.drawString("• ${insideName.replace(Regex("§."), "").take(24)} ×${inside.amount}", 370, minOf(590, y))
                    y += 24
                }
                if (contents.size > 6) { g.drawString("… 还有 ${contents.size - 6} 件", 370, minOf(590, y)) }
            }
            val damage = (meta as? Damageable)?.damage ?: 0
            if (item.type.maxDurability > 0) {
                g.drawString("耐久：${item.type.maxDurability - damage}/${item.type.maxDurability}", 350, minOf(570, y + 8))
            }
        } finally { g.dispose() }
        return encode(image)
    }

    fun renderEnderChest(snapshot: InventorySnapshot): ByteArray? {
        val background = enderChestBackground ?: return null
        val canvas = copyImage(background)
        val graphics = canvas.createGraphics()
        try {
            configureItemGraphics(graphics)
            val contents = snapshot.enderChest
            for (index in 0 until 27) {
                val bounds = Rectangle(
                    ENDER_X + index % 9 * ENDER_STEP_X,
                    ENDER_Y + index / 9 * ENDER_STEP_Y,
                    ENDER_SLOT_SIZE,
                    ENDER_SLOT_SIZE
                )
                drawSlot(graphics, contents.getOrNull(index), bounds, ENDER_ITEM_SIZE)
            }
        } finally {
            graphics.dispose()
        }
        return encode(canvas)
    }

    private fun drawPlayerPreview(graphics: Graphics2D, snapshot: InventorySnapshot) {
        val skin = SkinFetcher.fetchSkin(snapshot.playerName, snapshot.playerUuid, snapshot.skinProfile)
            ?: DefaultPlayerSkinProvider.defaultSkin(snapshot.playerUuid, Bukkit.getBukkitVersion())
        try {
            graphics.drawImage(
                playerModelRenderer.render(skin, snapshot.armorVisuals, equipmentAssets), PREVIEW_X, PREVIEW_Y, null
            )
        } catch (error: Exception) {
            logger.log(Level.WARNING, "盔甲模型渲染失败，改用普通模型: ${snapshot.playerName}", error)
            graphics.drawImage(playerModelRenderer.render(skin), PREVIEW_X, PREVIEW_Y, null)
        }
    }

    private fun drawSlot(graphics: Graphics2D, item: ItemStack?, bounds: Rectangle, itemSize: Int) {
        if (item == null || item.type.isAir || item.amount <= 0) return
        val texture = getTexture(item) ?: fallbackTexture ?: return
        val itemX = bounds.x + (bounds.width - itemSize) / 2
        val itemY = bounds.y + (bounds.height - itemSize) / 2
        graphics.composite = AlphaComposite.SrcOver
        graphics.drawImage(texture, itemX, itemY, itemSize, itemSize, null)

        if (item.enchantments.isNotEmpty()) {
            graphics.color = Color(130, 95, 255, 150)
            graphics.stroke = BasicStroke(3f)
            graphics.drawRoundRect(itemX + 1, itemY + 1, itemSize - 2, itemSize - 2, 8, 8)
        }
        if (item.amount > 1) drawAmount(graphics, bounds, item.amount)
        val maxDamage = item.type.maxDurability.toInt()
        val damage = (item.itemMeta as? Damageable)?.damage ?: 0
        if (maxDamage > 0 && damage > 0) drawDurability(graphics, bounds, maxDamage, damage)
    }

    private fun drawAmount(graphics: Graphics2D, bounds: Rectangle, amount: Int) {
        val text = amount.toString()
        graphics.font = agent.spigot.manager.FontManager.font(uiFontFamily, Font.BOLD, 26)
        val metrics = graphics.fontMetrics
        val x = bounds.x + bounds.width - 4 - metrics.stringWidth(text)
        val y = bounds.y + bounds.height - 4
        graphics.color = Color(0, 0, 0, 210)
        graphics.drawString(text, x + 2, y + 2)
        graphics.color = Color.WHITE
        graphics.drawString(text, x, y)
    }

    private fun drawDurability(
        graphics: Graphics2D,
        bounds: Rectangle,
        maxDamage: Int,
        damage: Int
    ) {
        val remaining = (1.0 - damage.toDouble() / maxDamage.toDouble()).coerceIn(0.0, 1.0)
        val x = bounds.x + 12
        val y = bounds.y + 96
        val width = 80
        graphics.color = Color(18, 18, 18, 230)
        graphics.fillRect(x, y, width, 6)
        graphics.color = if (remaining > 0.5) Color(73, 214, 112) else Color(238, 177, 47)
        graphics.fillRect(x, y, (width * remaining).toInt(), 6)
    }

    private val managementIcons = java.util.concurrent.ConcurrentHashMap<String,String>()
    /** Native bundled icons only; management queries do not download arbitrary head textures. */
    fun managementIcon(item: ItemStack): String? = runCatching {
        val key=item.type.key.toString()
        managementIcons[key]?.let { return it }
        val image=loadTexture(item.type)?:return null
        val bytes=java.io.ByteArrayOutputStream()
        javax.imageio.ImageIO.write(image,"png",bytes)
        val value="data:image/png;base64,"+java.util.Base64.getEncoder().encodeToString(bytes.toByteArray())
        if(managementIcons.size>=256)managementIcons.clear()
        managementIcons[key]=value
        value
    }.getOrNull()

    /** 服主自定义纹理目录：data/inventory-textures；init 时赋值。 */
    @Volatile private var customTextureDir: java.io.File? = null
    /** 自定义纹理缓存（文件以最后修改时间参与缓存键，改图即时生效）。 */
    private val customTextureCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, BufferedImage>?>()

    /** 材质包（zip 或已解压目录）缓存：包名 → 贴图键 → 图。键形如 minecraft:diamond_sword 或 diamond_sword。 */
    @Volatile private var packTextures: Map<String, BufferedImage>? = null
    @Volatile private var packStamp: Long = -1
    @Volatile private var selectedPack: String = ""

    private fun texturesDir(): java.io.File? = customTextureDir?.parentFile?.let { java.io.File(it.parentFile.parentFile, "inventory-textures") }

    /**
     * 扫描 data/inventory-textures/ 下的材质包：*.zip 直接按资源包结构读取
     * （assets/<命名空间>/textures/{item,block}/<路径>.png），子目录视为已解压的包。
     * selectedPack 非空时只加载该文件名；空 = 合并全部包（按文件名排序，后加载覆盖）。
     */
    private fun packTexturesFor(selected: String): Map<String, BufferedImage> {
        val dir = texturesDir() ?: return emptyMap()
        if (!dir.isDirectory) return emptyMap()
        var stamp = dir.listFiles()?.maxOfOrNull { it.lastModified() } ?: 0L
        if (packTextures != null && stamp == packStamp && selected == selectedPack) return packTextures ?: emptyMap()
        val zips = dir.listFiles { f -> f.isFile && (f.name.endsWith(".zip") || f.name.endsWith(".jar")) }
            ?.sortedBy { it.name } ?: emptyList()
        val folders = dir.listFiles { f -> f.isDirectory }?.sortedBy { it.name } ?: emptyList()
        val chosen = if (selected.isNotBlank()) zips.filter { it.name.equals(selected, true) } else zips
        val chosenFolders = if (selected.isNotBlank()) folders.filter { it.name.equals(selected, true) } else folders
        val map = HashMap<String, BufferedImage>()
        fun put(key: String, bytes: ByteArray) {
            runCatching { javax.imageio.ImageIO.read(java.io.ByteArrayInputStream(bytes)) }
                .getOrNull()?.let { map[key.lowercase()] = it }
        }
        for (zip in chosen) runCatching {
            java.util.zip.ZipFile(zip).use { zf ->
                for (entry in zf.entries()) {
                    if (entry.isDirectory) continue
                    val p = entry.name
                    val m = Regex("assets/([^/]+)/textures/(?:item|block)/(.+)\\.png$").find(p) ?: continue
                    val (ns, rest) = m.destructured
                    put("$ns:${rest.removeSuffix(".png")}", zf.getInputStream(entry).readBytes())
                }
            }
        }
        for (folder in chosenFolders) runCatching {
            folder.walkTopDown().filter { it.isFile && it.name.endsWith(".png") }.forEach { f ->
                val p = f.relativeTo(folder).path.replace('\\', '/')
                val m = Regex("assets/([^/]+)/textures/(?:item|block)/(.+)\\.png$").find(p) ?: return@forEach
                val (ns, rest) = m.destructured
                put("$ns:${rest.removeSuffix(".png")}", f.readBytes())
            }
        }
        packStamp = stamp; selectedPack = selected
        packTextures = map
        return map
    }

    /** 材质包查找：完整键 minecraft:diamond_sword → 短键 diamond_sword。 */
    private fun packTexture(item: Material): BufferedImage? {
        val packs = packTexturesFor(selectedPack)
        if (packs.isEmpty()) return null
        val key = item.key.key
        return packs["$key"] ?: packs["minecraft:$key"] ?: packs[key.substringAfter(':')]
    }

    /** 读取服主放在 data/inventory-textures/ 里的物品贴图；无则返回 null。 */
    private fun loadCustomTexture(item: Material): BufferedImage? {
        val dir = customTextureDir ?: return null
        if (!dir.isDirectory) return null
        for (name in listOf(item.name + ".png", item.name.lowercase() + ".png", item.key.key + ".png")) {
            val f = java.io.File(dir, name)
            if (!f.isFile) continue
            val stamp = f.lastModified()
            val cached = customTextureCache[name]
            if (cached != null && cached.first == stamp) return cached.second
            val image = runCatching { javax.imageio.ImageIO.read(f) }.getOrNull()
            customTextureCache[name] = image?.let { stamp to it }
            return image
        }
        return null
    }

    /**
     * 彩色文本绘制：解析 §0-9/a-f 颜色与 §l/§o/§m/§n 样式码，
     * 逐段设置颜色与字体后绘制；支持 MC 十六进制段（§x§R§R§G§G§B§B）。
     * @return 结束时的 x 坐标（便于拼接）。
     */
    private val mcPalette = mapOf(
        '0' to Color(0x00,0x00,0x00),'1' to Color(0x00,0x00,0xAA),'2' to Color(0x00,0xAA,0x00),'3' to Color(0x00,0xAA,0xAA),
        '4' to Color(0xAA,0x00,0x00),'5' to Color(0xAA,0x00,0xAA),'6' to Color(0xFF,0xAA,0x00),'7' to Color(0xAA,0xAA,0xAA),
        '8' to Color(0x55,0x55,0x55),'9' to Color(0x55,0x55,0xFF),'a' to Color(0x55,0xFF,0x55),'b' to Color(0x55,0xFF,0xFF),
        'c' to Color(0xFF,0x55,0x55),'d' to Color(0xFF,0x55,0xFF),'e' to Color(0xFF,0xFF,0x55),'f' to Color(0xFF,0xFF,0xFF))
    private fun drawColored(g: Graphics2D, text: String, x: Int, y: Int, base: Font, defaultColor: Color): Int {
        // 新版物品组件：displayName 可能是 JSON 文本组件（color/bold/italic/extras）——先展平为带 § 的旧式串
        val flattened = flattenComponent(text)
        return drawLegacyColored(g, flattened, x, y, base, defaultColor)
    }

    /**
     * 新版物品文本组件（1.20.5+ components）解析：
     * 接受 {"text":"...","color":"#RRGGBB","bold":true,"extra":[...]}、组件数组或纯字符串。
     * 颜色支持十六进制 #RRGGBB 与 MC 命名色；统一转成 § 段后再走旧式绘制。
     */
    private fun flattenComponent(text: String): String {
        val trimmed = text.trim()
        if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) return text
        return runCatching {
            val json = com.alibaba.fastjson.JSON.parse(trimmed)
            buildString { appendComponent(json) }
        }.getOrDefault(text)
    }

    private val namedMcColors = mapOf(
        "black" to '0',"dark_blue" to '1',"dark_green" to '2',"dark_aqua" to '3',"dark_red" to '4',
        "dark_purple" to '5',"gold" to '6',"gray" to '7',"dark_gray" to '8',"blue" to '9',
        "green" to 'a',"aqua" to 'b',"red" to 'c',"light_purple" to 'd',"yellow" to 'e',"white" to 'f')

    private fun StringBuilder.appendComponent(node: Any) {
        when (node) {
            is com.alibaba.fastjson.JSONArray -> node.forEach { appendComponent(it) }
            is String -> append(node)
            is com.alibaba.fastjson.JSONObject -> {
                val color = node.getString("color")
                if (color != null) {
                    if (color.startsWith("#") && Regex("#[0-9a-fA-F]{6}").matches(color)) {
                        // 十六进制色转 §x 段（渲染器已支持）
                        append("§x"); color.drop(1).lowercase().forEach { append('§'); append(it) }
                    } else namedMcColors[color.lowercase()]?.let { append('§'); append(it) }
                }
                node.getBoolean("bold")?.let { append(if (it) "§l" else "§r") }
                node.getBoolean("italic")?.let { append(if (it) "§o" else "§r") }
                append(node.getString("text") ?: "")
                node.getJSONArray("extra")?.forEach { appendComponent(it) }
            }
        }
    }

    /** 外部变量解析器（如 PlaceholderAPI）；由平台在启动时注入，null = 无。 */
    @Volatile var externalVariableResolver: ((playerName: String, text: String) -> String?)? = null

    /** 内置变量 + 外部解析器（PAPI 等）。offline=true 时跳过外部解析（离线快照无法安全求值）。 */
    private fun expandVariables(text: String, snapshot: InventorySnapshot?, offline: Boolean): String {
        var out = text
            .replace("{player}", snapshot?.playerName ?: "")
            .replace("{server}", runCatching { Bukkit.getServer().name }.getOrDefault(""))
            .replace("{online}", runCatching { Bukkit.getOnlinePlayers().size.toString() }.getOrDefault(""))
            .replace("{time}", java.time.LocalTime.now().withNano(0).toString())
        if (!offline) {
            externalVariableResolver?.let { resolver ->
                out = resolver(snapshot?.playerName ?: "", out) ?: out
            }
        }
        return out
    }

    private fun drawLegacyColored(g: Graphics2D, text: String, x: Int, y: Int, base: Font, defaultColor: Color): Int {
        var px = x
        var color = defaultColor
        var bold = false; var italic = false
        val plain = Font(base.family, Font.PLAIN, base.size)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '§' && i + 1 < text.length) {
                when (val code = text[i + 1].lowercaseChar()) {
                    'l' -> bold = true
                    'o' -> italic = true
                    'n' -> {} // 下划线由字体近似处理，暂不加下划线
                    'm' -> {} // 删除线同理
                    'r' -> { color = defaultColor; bold = false; italic = false }
                    in mcPalette -> color = mcPalette[code]!!
                    'x' -> if (i + 13 < text.length) {
                        val hex = buildString { for (k in 1..12 step 2) append(text[i + 1 + k]) }
                        if (hex.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }) {
                            color = Color(Integer.parseInt(hex, 16)); i += 13
                        }
                    }
                }
                i += 2; continue
            }
            var style = Font.PLAIN
            if (bold) style = style or Font.BOLD
            if (italic) style = style or Font.ITALIC
            g.font = Font(plain.family, style, base.size)
            g.color = color
            // 逐字符绘制以支持段内换色
            g.drawString(c.toString(), px, y)
            px += g.fontMetrics.charWidth(c)
            i++
        }
        return px
    }

    private fun getTexture(item: ItemStack): BufferedImage? {
        dynamicPlayerHead(item)?.let { return it }
        // 旗帜图案、单附魔附魔书按物品组件取图，不能走下面按材质的缓存。
        ItemVariantIcons.resolve(item)?.let { return it }
        if (item.type == Material.LEATHER_HELMET || item.type == Material.LEATHER_CHESTPLATE ||
            item.type == Material.LEATHER_LEGGINGS || item.type == Material.LEATHER_BOOTS
        ) {
            val color = (item.itemMeta as? LeatherArmorMeta)?.color?.asRGB()
                ?: Bukkit.getItemFactory().defaultLeatherColor.asRGB()
            runCatching { equipmentAssets.resolveLeatherItemTexture(item.type.key.key, color) }
                .onFailure { logger.log(Level.WARNING, "皮革物品贴图渲染失败: ${item.type}", it) }
                .getOrNull()?.let { return it }
        }
        val key = item.type.key.toString()
        textureCache[key]?.let { return it }
        // 材质包（zip/目录，资源包标准结构）优先；其次单文件自定义纹理；最后内置渲染
        packTexture(item.type)?.let { return textureCache.putIfAbsent(key, it) ?: it }
        val custom = runCatching { loadCustomTexture(item.type) }.getOrNull()
        if (custom != null) return textureCache.putIfAbsent(key, custom) ?: custom
        val loaded = loadTexture(item.type) ?: fallbackTexture ?: return null
        return textureCache.putIfAbsent(key, loaded) ?: loaded
    }

    private fun dynamicPlayerHead(item: ItemStack): BufferedImage? {
        if (item.type != Material.PLAYER_HEAD) return null
        val meta = item.itemMeta as? SkullMeta ?: return null
        val owner = meta.owningPlayer
        val ownerName = owner?.name ?: meta.owner ?: return null
        val profile = sequenceOf("getOwnerProfile", "getPlayerProfile")
            .mapNotNull { method -> runCatching { meta.javaClass.getMethod(method).invoke(meta) }.getOrNull() }
            .firstOrNull()
        val skin = SkinFetcher.fetchSkin(
            ownerName, owner?.uniqueId, ServerSkinProfile.fromProfile(profile)
        ) ?: return null
        return playerHeadCache.computeIfAbsent(skin.cacheKey) { renderPlayerHead(skin.image) }
    }

    private fun loadTexture(material: Material): BufferedImage? {
        val name = material.key.key
        loadResource("$RESOURCE_ROOT/special-variants/minecraft/$name.png")?.let { return applyTint(name, it) }
        loadResource("$RESOURCE_ROOT/overrides/items/minecraft/$name.png")?.let { return applyTint(name, it) }
        // 26.3 预烘焙物品图标：按原版物品定义与方块模型渲染，覆盖台阶、楼梯、栅栏、按钮、
        // 压力板、地毯、墙等原有贴图缺失的物品；方块模型已带群系色，只有少数平面图标需要补染色。
        loadResource("$RESOURCE_ROOT/generated-icons/minecraft/$name.png")?.let {
            return generatedIconTints[name]?.let { rgb -> tint(it, rgb) } ?: it
        }

        val direct = applyTint(name, loadResource("$RESOURCE_ROOT/assets/minecraft/$name.png"))
        if (material.isBlock && material.isSolid) {
            val top = applyTint("${name}_top", loadResource("$RESOURCE_ROOT/assets/minecraft/${name}_top.png"))
                ?: direct
            val side = applyTint("${name}_side", loadResource("$RESOURCE_ROOT/assets/minecraft/${name}_side.png"))
                ?: applyTint("${name}_front", loadResource("$RESOURCE_ROOT/assets/minecraft/${name}_front.png"))
                ?: direct
            if (top != null && side != null) return renderIsometricBlock(top, side)
        }
        return direct ?: fallbackTexture
    }

    /**
     * 按 [textureTints] 做乘法染色，保留原贴图的明暗层次。
     *
     * 原版把群系颜色乘到灰度贴图上得到最终颜色，这里用同样的算法（通道值 × 染色值 / 255），
     * 未列入 [textureTints] 的贴图原样返回。贴图很小（32×32），逐像素处理足够快。
     */
    private fun applyTint(name: String, image: BufferedImage?): BufferedImage? {
        val rgb = textureTints[name] ?: return image
        if (image == null) return null
        return tint(image, rgb)
    }

    private fun tint(image: BufferedImage, rgb: Int): BufferedImage {
        val tintR = (rgb shr 16) and 0xFF
        val tintG = (rgb shr 8) and 0xFF
        val tintB = rgb and 0xFF
        val tinted = BufferedImage(image.width, image.height, BufferedImage.TYPE_INT_ARGB)
        for (y in 0 until image.height) {
            for (x in 0 until image.width) {
                val argb = image.getRGB(x, y)
                val alpha = argb ushr 24
                if (alpha == 0) continue
                val r = (((argb shr 16) and 0xFF) * tintR) / 255
                val g = (((argb shr 8) and 0xFF) * tintG) / 255
                val b = ((argb and 0xFF) * tintB) / 255
                tinted.setRGB(x, y, (alpha shl 24) or (r shl 16) or (g shl 8) or b)
            }
        }
        return tinted
    }

    private fun renderPlayerHead(skin: BufferedImage): BufferedImage {
        val normalized = if (skin.height == 64) skin else BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB).also {
            it.createGraphics().run {
                drawImage(skin, 0, 0, null)
                dispose()
            }
        }
        val top = headFace(normalized, 8, 0, 40, 0)
        val front = headFace(normalized, 8, 8, 40, 8)
        val side = headFace(normalized, 0, 8, 32, 8)
        return renderIsometricBlock(top, front, side)
    }

    private fun headFace(
        skin: BufferedImage,
        baseX: Int,
        baseY: Int,
        overlayX: Int,
        overlayY: Int
    ): BufferedImage {
        val face = BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB)
        face.createGraphics().run {
            setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR)
            drawImage(skin, 0, 0, 8, 8, baseX, baseY, baseX + 8, baseY + 8, null)
            if (skin.height >= overlayY + 8) {
                drawImage(skin, 0, 0, 8, 8, overlayX, overlayY, overlayX + 8, overlayY + 8, null)
            }
            dispose()
        }
        return face
    }

    private fun renderIsometricBlock(top: BufferedImage, side: BufferedImage): BufferedImage =
        renderIsometricBlock(top, side, side)

    private fun renderIsometricBlock(
        top: BufferedImage,
        front: BufferedImage,
        right: BufferedImage
    ): BufferedImage {
        val result = BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB)
        val graphics = result.createGraphics()
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR)
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val centerX = 32
            val topY = 6
            val halfWidth = 25
            val halfHeight = 13
            val sideHeight = 31
            drawFace(
                graphics,
                top,
                intArrayOf(
                    centerX, topY,
                    centerX + halfWidth, topY + halfHeight,
                    centerX, topY + halfHeight * 2,
                    centerX - halfWidth, topY + halfHeight
                )
            )
            drawFace(
                graphics,
                shade(front, 0.80),
                intArrayOf(
                    centerX - halfWidth, topY + halfHeight,
                    centerX, topY + halfHeight * 2,
                    centerX, topY + halfHeight * 2 + sideHeight,
                    centerX - halfWidth, topY + halfHeight + sideHeight
                )
            )
            drawFace(
                graphics,
                shade(right, 0.68),
                intArrayOf(
                    centerX, topY + halfHeight * 2,
                    centerX + halfWidth, topY + halfHeight,
                    centerX + halfWidth, topY + halfHeight + sideHeight,
                    centerX, topY + halfHeight * 2 + sideHeight
                )
            )
        } finally {
            graphics.dispose()
        }
        return result
    }

    private fun drawFace(graphics: Graphics2D, texture: BufferedImage, target: IntArray) {
        val width = texture.width.toDouble()
        val height = texture.height.toDouble()
        val transform = AffineTransform(
            (target[2] - target[0]) / width,
            (target[3] - target[1]) / width,
            (target[6] - target[0]) / height,
            (target[7] - target[1]) / height,
            target[0].toDouble(),
            target[1].toDouble()
        )
        val oldClip = graphics.clip
        graphics.clip = java.awt.Polygon(
            intArrayOf(target[0], target[2], target[4], target[6]),
            intArrayOf(target[1], target[3], target[5], target[7]),
            4
        )
        graphics.drawImage(texture, transform, null)
        graphics.clip = oldClip
    }

    private fun shade(source: BufferedImage, factor: Double): BufferedImage {
        val result = BufferedImage(source.width, source.height, BufferedImage.TYPE_INT_ARGB)
        for (y in 0 until source.height) for (x in 0 until source.width) {
            val argb = source.getRGB(x, y)
            val alpha = argb ushr 24
            val red = (((argb ushr 16) and 0xff) * factor).toInt().coerceAtMost(255)
            val green = (((argb ushr 8) and 0xff) * factor).toInt().coerceAtMost(255)
            val blue = ((argb and 0xff) * factor).toInt().coerceAtMost(255)
            result.setRGB(x, y, (alpha shl 24) or (red shl 16) or (green shl 8) or blue)
        }
        return result
    }

    private fun composeInventoryBackground(wallpaper: BufferedImage, fit: String): BufferedImage {
        val result = wallpaper(wallpaper, INVENTORY_WIDTH, INVENTORY_HEIGHT, fit)
        val graphics = result.createGraphics()
        try {
            configureBackgroundGraphics(graphics)
            for (index in 0 until 27) {
                drawSelectionCard(
                    graphics,
                    Rectangle(
                        STORAGE_X + index % 9 * STORAGE_STEP_X + 2,
                        STORAGE_Y + index / 9 * STORAGE_STEP_Y + 2,
                        SLOT_SIZE - 4,
                        SLOT_SIZE - 4
                    ),
                    cardFill
                )
            }
            for (index in 0 until 9) {
                drawSelectionCard(
                    graphics,
                    Rectangle(STORAGE_X + index * STORAGE_STEP_X + 2, HOTBAR_Y + 2, SLOT_SIZE - 4, SLOT_SIZE - 4),
                    cardFill
                )
            }
            armorPositions.values.forEach { drawSelectionCard(graphics, inset(it, 2), cardFill) }
            drawSelectionCard(graphics, inset(offhandPosition, 2), cardFill)
            drawSelectionCard(
                graphics,
                Rectangle(PREVIEW_X, PREVIEW_Y, PREVIEW_WIDTH, PREVIEW_HEIGHT),
                playerFill,
                14
            )
            drawOuterFrame(graphics, INVENTORY_WIDTH, INVENTORY_HEIGHT)
        } finally {
            graphics.dispose()
        }
        return result
    }

    private fun composeEnderChestBackground(wallpaper: BufferedImage, fit: String): BufferedImage {
        val result = wallpaper(wallpaper, ENDER_WIDTH, ENDER_HEIGHT, fit)
        val graphics = result.createGraphics()
        try {
            configureBackgroundGraphics(graphics)
            for (index in 0 until 27) {
                drawSelectionCard(
                    graphics,
                    Rectangle(
                        ENDER_X + index % 9 * ENDER_STEP_X + 2,
                        ENDER_Y + index / 9 * ENDER_STEP_Y + 2,
                        ENDER_SLOT_SIZE - 4,
                        ENDER_SLOT_SIZE - 4
                    ),
                    cardFill
                )
            }
            drawOuterFrame(graphics, ENDER_WIDTH, ENDER_HEIGHT)
        } finally {
            graphics.dispose()
        }
        return result
    }

    private fun wallpaper(source: BufferedImage, width: Int, height: Int, fit: String): BufferedImage {
        val result = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val graphics = result.createGraphics()
        try {
            configureBackgroundGraphics(graphics)
            val clip: Shape = RoundRectangle2D.Float(2f, 2f, width - 4f, height - 4f, 60f, 60f)
            graphics.clip(clip)
            if (fit == "stretch") {
                graphics.drawImage(source, 0, 0, width, height, null)
            } else {
                val scale = max(width.toDouble() / source.width, height.toDouble() / source.height)
                val scaledWidth = max(1, ceil(source.width * scale).toInt())
                val scaledHeight = max(1, ceil(source.height * scale).toInt())
                graphics.drawImage(
                    source,
                    (width - scaledWidth) / 2,
                    (height - scaledHeight) / 2,
                    scaledWidth,
                    scaledHeight,
                    null
                )
            }
        } finally {
            graphics.dispose()
        }
        return result
    }

    private fun drawSelectionCard(
        graphics: Graphics2D,
        bounds: Rectangle,
        fill: Color,
        arc: Int = 10
    ) {
        val originalPaint = graphics.paint
        graphics.paint = GradientPaint(
            0f, bounds.y.toFloat(), Color(244, 247, 249, (fill.alpha * 1.15).toInt()),
            0f, (bounds.y + bounds.height).toFloat(), Color(214, 221, 226, (fill.alpha * 0.65).toInt())
        )
        graphics.fillRoundRect(bounds.x, bounds.y, bounds.width, bounds.height, arc, arc)
        graphics.paint = originalPaint
        graphics.stroke = BasicStroke(1.2f)
        graphics.color = cardEdge
        graphics.drawRoundRect(bounds.x, bounds.y, bounds.width - 1, bounds.height - 1, arc, arc)
        graphics.stroke = BasicStroke(1f)
        graphics.color = cardInnerEdge
        graphics.drawRoundRect(bounds.x + 2, bounds.y + 2, bounds.width - 5, bounds.height - 5, arc, arc)
    }

    private fun drawOuterFrame(graphics: Graphics2D, width: Int, height: Int) {
        graphics.stroke = BasicStroke(4f)
        graphics.color = Color(245, 252, 253, 210)
        graphics.draw(RoundRectangle2D.Float(2f, 2f, width - 5f, height - 5f, 60f, 60f))
        graphics.stroke = BasicStroke(1f)
        graphics.color = Color(20, 35, 47, 210)
        graphics.draw(RoundRectangle2D.Float(0.5f, 0.5f, width - 2f, height - 2f, 62f, 62f))
    }

    private fun loadCustomWallpaper(directory: File, fileName: String): BufferedImage? {
        val safeName = fileName.trim()
        if (!safeName.matches(Regex("[A-Za-z0-9._-]+\\.png"))) {
            logger.warning("忽略不安全的自定义底图文件名: $fileName")
            return null
        }
        val root = directory.canonicalFile
        val file = File(root, safeName).canonicalFile
        if (!file.path.startsWith(root.path + File.separator) || !file.isFile) {
            logger.warning("找不到自定义背包底图: ${file.absolutePath}")
            return null
        }
        return try {
            if (file.length() > MAX_BACKGROUND_BYTES) {
                logger.warning("自定义背包底图超过 16 MiB: ${file.absolutePath}")
                null
            } else {
                val image = ImageIO.read(file)
                val pixels = if (image == null) Long.MAX_VALUE else image.width.toLong() * image.height.toLong()
                if (image == null || image.width < 1 || image.height < 1 || pixels > MAX_BACKGROUND_PIXELS) {
                    logger.warning("自定义背包底图无法读取或尺寸不安全: ${file.absolutePath}")
                    null
                } else image
            }
        } catch (error: Exception) {
            logger.log(Level.WARNING, "读取自定义背包底图失败: ${file.absolutePath}", error)
            null
        }
    }

    private fun loadResource(path: String): BufferedImage? = try {
        val stream: InputStream? = InventoryRenderer::class.java.classLoader.getResourceAsStream(path)
        stream?.use {
            val image = ImageIO.read(it) ?: return null
            if (image.height > image.width && image.height > 16) {
                image.getSubimage(0, 0, image.width, image.width)
            } else image
        }
    } catch (_: Exception) {
        null
    }

    private fun solidWallpaper(): BufferedImage = BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB).also {
        it.setRGB(0, 0, Color(45, 58, 72).rgb)
    }

    private fun copyImage(source: BufferedImage): BufferedImage =
        BufferedImage(source.width, source.height, BufferedImage.TYPE_INT_ARGB).also { target ->
            target.createGraphics().run {
                drawImage(source, 0, 0, null)
                dispose()
            }
        }

    private fun encode(image: BufferedImage): ByteArray? = try {
        drawWatermark(image)
        ByteArrayOutputStream(256 * 1024).use { output ->
            if (!ImageIO.write(image, "PNG", output)) null else output.toByteArray()
        }
    } catch (error: Exception) {
        logger.log(Level.WARNING, "背包图片编码失败", error)
        null
    }

    private fun drawWatermark(image: BufferedImage) {
        val text = "Textures: faithfulpack.net"
        val graphics = image.createGraphics()
        try {
            graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            graphics.font = agent.spigot.manager.FontManager.font(uiFontFamily, Font.PLAIN, 18)
            val metrics = graphics.fontMetrics
            val x = image.width - metrics.stringWidth(text) - 16
            val y = image.height - 16
            graphics.composite = AlphaComposite.SrcOver.derive(0.45f)
            graphics.color = Color(255, 255, 255)
            graphics.drawString(text, x, y)
            graphics.composite = AlphaComposite.SrcOver
        } finally {
            graphics.dispose()
        }
    }

    private fun configureItemGraphics(graphics: Graphics2D) {
        graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR)
        graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
    }

    private fun configureBackgroundGraphics(graphics: Graphics2D) {
        graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
    }

    private fun inset(bounds: Rectangle, amount: Int): Rectangle = Rectangle(
        bounds.x + amount,
        bounds.y + amount,
        bounds.width - amount * 2,
        bounds.height - amount * 2
    )
}
