package agentcheck

import agent.spigot.inventory.InventoryRenderer
import agent.spigot.inventory.InventorySnapshot
import agent.spigot.onlinelist.AvatarCache
import agent.spigot.onlinelist.OnlineListPlayer
import agent.spigot.onlinelist.OnlineListRenderer
import agent.spigot.onlinelist.ServerSnapshot
import agent.spigot.chatlog.ChatLogRenderer
import agent.spigot.chatlog.ChatLogStore
import agent.spigot.manager.FontManager
import org.bukkit.Material
import org.bukkit.enchantments.Enchantment
import org.bukkit.inventory.ItemStack
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.Executor
import javax.imageio.ImageIO
import kotlin.test.*

/** 图片生成矩阵：把每类图片真实渲染成 PNG 存档，供人工/视觉复核。 */
class ImageMatrixTest {
    private lateinit var outDir: File

    /** 单元测试环境无 Bukkit Server：注入最小 Proxy 垫片，仅满足渲染器的 ItemFactory/在线列表查询。 */
    @BeforeTest fun bukkitShim() {
        val serverField = org.bukkit.Bukkit::class.java.getDeclaredField("server").apply { isAccessible = true }
        if (serverField.get(null) != null) return
        val metaFactory = java.lang.reflect.Proxy.newProxyInstance(
            javaClass.classLoader, arrayOf(org.bukkit.inventory.ItemFactory::class.java)
        ) { proxy, method, args ->
            when (method.name) {
                "getItemMeta" -> null // 纯材质物品：无自定义 meta
                "asMetaFor" -> args?.firstOrNull()
                "equals" -> args?.firstOrNull() === proxy
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "ItemFactory-Shim"
                else -> null
            }
        }
        val server = java.lang.reflect.Proxy.newProxyInstance(
            javaClass.classLoader, arrayOf(org.bukkit.Server::class.java)
        ) { _, method, args ->
            when (method.name) {
                "getItemFactory" -> metaFactory
                "getOnlinePlayers" -> emptyList<Any>()
                "getPlayerExact" -> null
                "getLogger" -> java.util.logging.Logger.getLogger("bukkit-shim")
                "getName" -> "Matrix-Shim"
                "getWorlds" -> emptyList<Any>()
                else -> when (method.returnType) {
                    Boolean::class.java, java.lang.Boolean::class.java -> false
                    Int::class.javaPrimitiveType, java.lang.Integer::class.java -> 0
                    else -> null
                }
            }
        }
        serverField.set(null, server)
    }

    @BeforeTest fun fontsAndDir() {
        if (!agent.spigot.manager.FontManager.isBundledReady())
            agent.spigot.manager.FontManager.initialize(File("/tmp/imagematrix-fonts"))
        outDir = File("/workspace/HuHoBot/verification/images").apply { mkdirs() }
    }

    private fun png(name: String, bytes: ByteArray?) {
        requireNotNull(bytes) { "$name 为空" }
        File(outDir, name).writeBytes(bytes)
        val img = ImageIO.read(ByteArrayInputStream(bytes))
        assertNotNull(img, name)
        assertTrue(bytes.size > 5000, "$name 太小：${bytes.size}")
    }

    private fun flatImage(color: Color) = BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB).apply {
        createGraphics().also { g -> g.color = color; g.fillRect(0, 0, 8, 8); g.dispose() }
    }

    private fun pngBytes(color: Color): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        javax.imageio.ImageIO.write(flatImage(color), "png", out)
        return out.toByteArray()
    }

    @Test fun onlinelistImage() {
        val players = (1..5).map { n ->
            OnlineListPlayer("Player$n", UUID.randomUUID().toString(), null, false)
        }
        val snapshot = ServerSnapshot(
            "Matrix 测试服务器", 50, 5, players,
            motd = "<green>欢迎加入 <bold>Matrix</bold> 服务器\n<gray> QQ 群 123456",
            serverIp = "mc.matrix.example", brand = "Paper", tps = 19.8, mspt = 9.4,
            memoryUsedMb = 2000, memoryMaxMb = 4096
        )
        val renderer = OnlineListRenderer(
            AvatarCache(Executor { it.run() }, 100, 100, 128, true, sources = emptyList(),
                fetcher = { url -> pngBytes(Color(Color.HSBtoRGB(url.length / 60f, 0.6f, 0.9f))) }),
            5, "", "POWERED BY HUHOBOT", customLines = listOf("<green>Matrix 图片生成矩阵"))
        png("matrix-查在线.png", renderer.render(snapshot))
    }

    @Test fun inventoryImages() {
        InventoryRenderer.init(File("/tmp/imagematrix-inv"))
        // 单元测试环境无 Bukkit ItemFactory，自定义名称/lore 的彩色渲染由 drawColored 单元逻辑保证；
        // 此处用纯材质物品生成整页网格图（纹理与数量/耐久渲染真实 exercised）。
        fun item(type: Material, amount: Int = 1): ItemStack = ItemStack(type, amount)
        val storage: List<ItemStack?> = listOf(
            item(Material.DIAMOND_SWORD), item(Material.GOLDEN_APPLE, 3), item(Material.ENDER_PEARL, 16),
            item(Material.BOOK), null, null, item(Material.COOKED_BEEF, 64), item(Material.OBSIDIAN, 32),
            item(Material.NETHERITE_AXE), item(Material.TOTEM_OF_UNDYING), item(Material.ELYTRA),
            item(Material.SHULKER_BOX), item(Material.ENCHANTING_TABLE), item(Material.BEACON)
        ) + List(22) { null }
        val snapshot = InventorySnapshot("MatrixPlayer", UUID.randomUUID(), System.currentTimeMillis(),
            storage, List(4) { null }, null, List(27) { null })
        png("matrix-背包.png", InventoryRenderer.render(snapshot) ?: ByteArray(0))
        png("matrix-单件物品.png", InventoryRenderer.renderSingleItem(snapshot, storage[0]!!, 0, false) ?: ByteArray(0))
        png("matrix-末影箱.png", InventoryRenderer.renderEnderChest(snapshot) ?: ByteArray(0))
    }

    @Test fun chatImages() {
        val entries = listOf(
            ChatLogStore.Entry("XiaoMing", "小明", "大家晚上好！今晚八点打末影龙。", System.currentTimeMillis() - 60000),
            ChatLogStore.Entry("Astra", "星尘", "§6我记得龙巢坐标在 0,64,0 附近。", System.currentTimeMillis() - 30000),
            ChatLogStore.Entry("Borealis", "北极光", "我已经把装备修好了，附魔也补满了。", System.currentTimeMillis() - 10000)
        )
        png("matrix-聊天记录.png", ChatLogRenderer.render("Matrix 测试服务器", entries, 1, 1, 3, null, 80))
        png("matrix-单玩家聊天.png", ChatLogRenderer.render("Matrix 测试服务器", listOf(entries[0]), 1, 1, 1, "XiaoMing", 80))
    }
}
