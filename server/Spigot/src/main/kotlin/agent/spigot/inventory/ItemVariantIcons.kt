package agent.spigot.inventory

import org.bukkit.Material
import org.bukkit.block.banner.Pattern
import org.bukkit.enchantments.Enchantment
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.BannerMeta
import org.bukkit.inventory.meta.EnchantmentStorageMeta
import java.awt.AlphaComposite
import java.awt.image.BufferedImage
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.imageio.ImageIO

/**
 * 同一种材质按物品组件显示不同图标：旗帜按图案层实时合成，单附魔的附魔书换成对应附魔的图标。
 *
 * 移植自薄荷喵（MintCat）的 BannerIconCompositor 与 BukkitItemVariantTextureHints。
 * 插件按 Spigot 1.16.5 API 编译、运行在 1.18～26.x，读取旗帜图案键时按新到旧逐个反射尝试。
 */
internal object ItemVariantIcons {
    private const val BANNER_ROOT = "inventory/faithful32x/runtime-composites/banner"
    private const val BOOK_ROOT = "inventory/faithful32x/overrides/items/variants/minecraft/enchanted_book"
    /** 原版最多渲染 16 层图案，多出的层（命令加的）忽略。 */
    private const val MAX_LAYERS = 16
    private const val CACHE_LIMIT = 256

    /** 原版 DyeColor 的贴图漫反射色，客户端用它给旗帜各层染色。 */
    private val dyeRgb = mapOf(
        "white" to 0xF9FFFE, "orange" to 0xF9801D, "magenta" to 0xC74EBD, "light_blue" to 0x3AB3DA,
        "yellow" to 0xFED83D, "lime" to 0x80C71F, "pink" to 0xF38BAA, "gray" to 0x474F52,
        "light_gray" to 0x9D9D97, "cyan" to 0x169C9C, "purple" to 0x8932B8, "blue" to 0x3C44AA,
        "brown" to 0x835432, "green" to 0x5E7C16, "red" to 0xB02E26, "black" to 0x1D1D21
    )

    /** 1.20.5 之前 PatternType 是枚举，名字与现在的图案键不完全一致。 */
    private val legacyPatternNames = mapOf(
        "stripe_small" to "small_stripes",
        "diagonal_left_mirror" to "diagonal_up_left",
        "diagonal_right_mirror" to "diagonal_up_right",
        "circle_middle" to "circle",
        "rhombus_middle" to "rhombus",
        "half_vertical_mirror" to "half_vertical_right",
        "half_horizontal_mirror" to "half_horizontal_bottom"
    )

    private val textures = ConcurrentHashMap<String, java.util.Optional<BufferedImage>>()
    private val bannerCache = object : LinkedHashMap<String, BufferedImage>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, BufferedImage>?) = size > CACHE_LIMIT
    }

    /** 返回该物品的变体图标；不是旗帜/附魔书，或没有对应素材时返回 null，交回常规查找。 */
    fun resolve(item: ItemStack): BufferedImage? = runCatching {
        when {
            item.type == Material.ENCHANTED_BOOK -> enchantedBook(item)
            item.type.name.endsWith("_BANNER") && !item.type.name.endsWith("_WALL_BANNER") -> banner(item)
            else -> null
        }
    }.getOrNull()

    fun clearCache() {
        synchronized(bannerCache) { bannerCache.clear() }
        textures.clear()
    }

    // ---------------------------------------------------------------- 附魔书

    /** 与附加包的组件选择规则一致：只有恰好一种存储附魔、且等级在原版范围内才换图标。 */
    private fun enchantedBook(item: ItemStack): BufferedImage? {
        val meta = item.itemMeta as? EnchantmentStorageMeta ?: return null
        val stored = meta.storedEnchants
        if (stored.size != 1) return null
        val (enchantment, level) = stored.entries.first()
        val fileName = enchantedBookFile(enchantmentKey(enchantment) ?: return null, level) ?: return null
        return texture("$BOOK_ROOT/$fileName.png")
    }

    internal fun enchantedBookFile(rawKey: String, level: Int): String? {
        val key = rawKey.trim().lowercase(Locale.ROOT)
        val maxLevel = bookMaxLevel(key)
        if (level < 1 || level > maxLevel) return null
        var fileName = when (key) {
            "minecraft:binding_curse" -> "curse_of_binding"
            "minecraft:vanishing_curse" -> "curse_of_vanishing"
            else -> key.removePrefix("minecraft:")
        }
        if (maxLevel > 1) fileName += level
        return fileName
    }

    private fun enchantmentKey(enchantment: Enchantment): String? =
        runCatching { enchantment.key.toString() }.getOrNull()

    private fun bookMaxLevel(key: String): Int = when (key) {
        "minecraft:aqua_affinity", "minecraft:binding_curse", "minecraft:channeling",
        "minecraft:flame", "minecraft:infinity", "minecraft:mending", "minecraft:multishot",
        "minecraft:silk_touch", "minecraft:vanishing_curse" -> 1
        "minecraft:fire_aspect", "minecraft:frost_walker", "minecraft:knockback",
        "minecraft:punch" -> 2
        "minecraft:depth_strider", "minecraft:fortune", "minecraft:looting", "minecraft:loyalty",
        "minecraft:luck_of_the_sea", "minecraft:lunge", "minecraft:lure", "minecraft:quick_charge",
        "minecraft:respiration", "minecraft:riptide", "minecraft:soul_speed",
        "minecraft:sweeping_edge", "minecraft:swift_sneak", "minecraft:thorns",
        "minecraft:unbreaking", "minecraft:wind_burst" -> 3
        "minecraft:blast_protection", "minecraft:breach", "minecraft:feather_falling",
        "minecraft:fire_protection", "minecraft:piercing", "minecraft:projectile_protection",
        "minecraft:protection" -> 4
        "minecraft:bane_of_arthropods", "minecraft:density", "minecraft:efficiency",
        "minecraft:impaling", "minecraft:power", "minecraft:sharpness", "minecraft:smite" -> 5
        else -> 0
    }

    // ---------------------------------------------------------------- 旗帜

    private fun banner(item: ItemStack): BufferedImage? {
        val baseColor = item.type.name.lowercase(Locale.ROOT).removeSuffix("_banner")
        if (baseColor !in dyeRgb) return null
        val layers = (item.itemMeta as? BannerMeta)?.let { meta ->
            runCatching { meta.patterns }.getOrDefault(emptyList()).take(MAX_LAYERS).mapNotNull(::layer)
        }.orEmpty()
        return composeBanner(baseColor, layers)
    }

    private fun layer(pattern: Pattern): Pair<String, String>? = runCatching {
        val color = pattern.color.name.lowercase(Locale.ROOT)
        val key = patternKey(pattern.pattern as Any) ?: return null
        if (color in dyeRgb) key to color else null
    }.getOrNull()

    /**
     * 图案键（不带命名空间）：注册表 getKey（新版推荐）→ Keyed.getKey（1.20.5 起，已标记待删除）→
     * 1.20.5 之前的枚举名。反射只走公开的 org.bukkit.Registry 接口，避免访问实现类的非公开方法。
     */
    private fun patternKey(type: Any): String? {
        runCatching {
            val registryType = Class.forName("org.bukkit.Registry")
            val registry = registryType.getField("BANNER_PATTERN").get(null)
            registryType.methods.firstOrNull { it.name == "getKey" && it.parameterCount == 1 }
                ?.invoke(registry, type)?.toString()
        }.getOrNull()?.let { return vanillaPath(it) }
        if (type !is Enum<*>) {
            runCatching { (type as? org.bukkit.Keyed)?.key?.toString() }.getOrNull()?.let { return vanillaPath(it) }
        }
        return (type as? Enum<*>)?.name?.lowercase(Locale.ROOT)?.let { legacyPatternNames[it] ?: it }
    }

    /** 只接受原版命名空间；数据包自定义图案没有内置贴图，跳过该层。 */
    private fun vanillaPath(key: String): String? {
        val normalized = key.trim().lowercase(Locale.ROOT)
        if (!normalized.startsWith("minecraft:")) return null
        return normalized.removePrefix("minecraft:").takeIf { it.matches(Regex("[a-z0-9_]+")) && it != "banner_base" }
    }

    private fun composeBanner(baseColor: String, layers: List<Pair<String, String>>): BufferedImage? {
        val cacheKey = buildString {
            append(baseColor)
            layers.forEach { (pattern, color) -> append('|').append(pattern).append('=').append(color) }
        }
        synchronized(bannerCache) { bannerCache[cacheKey]?.let { return it } }
        val cloth = texture("$BANNER_ROOT/banner_base.png") ?: return null
        val basePattern = texture("$BANNER_ROOT/base.png") ?: return null
        if (cloth.width != cloth.height || cloth.width % 64 != 0) return null
        val s = cloth.width / 64

        // 原版 64×64 旗帜贴图里正面的 UV（按贴图分辨率放大）：旗面、横杆、旗杆。
        val flag = crop(cloth, 1 * s, 1 * s, 20 * s, 40 * s)
        flag.createGraphics().apply {
            composite = AlphaComposite.SrcOver
            drawImage(tint(crop(basePattern, 1 * s, 1 * s, 20 * s, 40 * s), dyeRgb.getValue(baseColor)), 0, 0, null)
            for ((pattern, color) in layers) {
                val texture = texture("$BANNER_ROOT/$pattern.png") ?: continue
                if (texture.width != cloth.width || texture.height != cloth.height) continue
                drawImage(tint(crop(texture, 1 * s, 1 * s, 20 * s, 40 * s), dyeRgb.getValue(color)), 0, 0, null)
            }
            dispose()
        }
        val result = BufferedImage(48 * s, 48 * s, BufferedImage.TYPE_INT_ARGB)
        result.createGraphics().apply {
            composite = AlphaComposite.SrcOver
            drawImage(crop(cloth, 46 * s, 2 * s, 2 * s, 42 * s), 23 * s, 6 * s, null)
            drawImage(crop(cloth, 2 * s, 44 * s, 20 * s, 2 * s), 14 * s, 4 * s, null)
            drawImage(flag, 14 * s, 6 * s, null)
            dispose()
        }
        synchronized(bannerCache) { bannerCache[cacheKey] = result }
        return result
    }

    // ---------------------------------------------------------------- 工具

    private fun texture(path: String): BufferedImage? = textures.computeIfAbsent(path) {
        java.util.Optional.ofNullable(runCatching {
            ItemVariantIcons::class.java.classLoader.getResourceAsStream(path)?.use { ImageIO.read(it) }
        }.getOrNull())
    }.orElse(null)

    private fun crop(source: BufferedImage, x: Int, y: Int, width: Int, height: Int): BufferedImage {
        val result = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        for (row in 0 until height) for (column in 0 until width) {
            result.setRGB(column, row, source.getRGB(x + column, y + row))
        }
        return result
    }

    private fun tint(source: BufferedImage, rgb: Int): BufferedImage {
        val red = (rgb ushr 16) and 0xFF
        val green = (rgb ushr 8) and 0xFF
        val blue = rgb and 0xFF
        val result = BufferedImage(source.width, source.height, BufferedImage.TYPE_INT_ARGB)
        for (y in 0 until source.height) for (x in 0 until source.width) {
            val argb = source.getRGB(x, y)
            val alpha = argb ushr 24
            if (alpha == 0) continue
            val r = ((argb ushr 16) and 0xFF) * red / 255
            val g = ((argb ushr 8) and 0xFF) * green / 255
            val b = (argb and 0xFF) * blue / 255
            result.setRGB(x, y, (alpha shl 24) or (r shl 16) or (g shl 8) or b)
        }
        return result
    }
}
