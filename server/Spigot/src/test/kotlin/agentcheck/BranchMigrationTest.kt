package agentcheck

import agent.migration.BranchMigration
import org.bukkit.configuration.file.YamlConfiguration
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 分支迁移：官方适配器/旧版本 jar 直接替换为本分支时的配置迁移与 URL 矫正。 */
class BranchMigrationTest {

    private fun yamlLoader(file: File): Map<String, String> {
        val yaml = YamlConfiguration.loadConfiguration(file)
        val out = mutableMapOf<String, String>()
        for (key in yaml.getKeys(true)) {
            val v = yaml.get(key) ?: continue
            if (v is org.bukkit.configuration.ConfigurationSection) continue
            out[key] = if (v is List<*>) com.alibaba.fastjson.JSON.toJSONString(v) else v.toString()
        }
        return out
    }

    /** 场景 1：官方 SpigotAdapter 的 jar 直接替换为本分支（不删插件文件夹）。 */
    @Test
    fun migratesOfficialSpigotAdapterAndCorrectsUrls() {
        val root = java.nio.file.Files.createTempDirectory("mig").toFile()
        val ourDir = File(root, "HuHoBotPenguin").apply { mkdirs() }
        val ourConfig = File(ourDir, "config.yml")
        val officialDir = File(root, "HuHoBot").apply { mkdirs() }
        // 官方 SpigotAdapter config（真实字段结构）
        File(officialDir, "config.yml").writeText(
            """
            serverId: abc123
            hashKey: key456
            chatFormat:
              from_game: "<{name}> {msg}"
              from_group: "群:<{nick}> {msg}"
              post_chat: true
              post_prefix: "!"
            motd:
              server_ip: "mc.example.com"
              server_port: 25565
              api: "https://motdbe.blackbe.work/status_img/java?host={server_ip}:{server_port}"
              text: "共{online}人在线"
              post_img: true
            whiteList:
              add: "whitelist add {name}"
              del: "whitelist remove {name}"
            customCommand:
              - key: "加白名"
                command: "whitelist add &1"
                permission: 0
            """.trimIndent()
        )
        // 本分支已有最小配置（模拟已装但未迁移）
        ourConfig.writeText("bot:\n  app-id: ''\n  secret: ''\n")

        BranchMigration.flatYamlLoader = ::yamlLoader
        val migrated = BranchMigration.run(ourDir, ourConfig) { }

        assertTrue(migrated, "应检测到官方发行版并执行迁移")
        val text = ourConfig.readText()
        // 字段迁移
        assertTrue(text.contains("chat-format"), "聊天格式应迁入")
        assertTrue(text.contains("from-game") && text.contains("<{name}> {msg}"), "游戏聊天格式应保留")
        assertTrue(text.contains("群:<{nick}> {msg}"), "群聊天格式应保留")
        assertTrue(text.contains("start-with"), "触发前缀应迁入")
        assertTrue(text.contains("whitelist add {name}"), "白名单命令应迁入")
        assertTrue(text.contains("加白名"), "自定义命令应迁入")
        // URL 矫正：官方默认 motd API → 本分支默认
        assertTrue(!text.contains("blackbe.work"), "官方默认 MOTD 地址必须被矫正")
        assertTrue(text.contains("motd.minebbs.com"), "应替换为本分支默认 MOTD 地址")
        // 分支标记
        assertTrue(text.contains("id: agent"), "应写入分支标识")
        assertTrue(text.contains("migrated-from"), "应记录迁移来源")
        // 幂等：二次运行不再迁移
        assertEquals(false, BranchMigration.run(ourDir, ourConfig) { }, "迁移必须幂等")
        // 旧发行版目录原样保留
        assertTrue(File(officialDir, "config.yml").exists(), "旧插件文件夹不得被修改或删除")
        assertEquals("abc123", yamlLoader(File(officialDir, "config.yml"))["serverId"], "官方凭据不得被改动")
        // 备份存在
        val backup = File(ourDir, "migration-backup")
        assertTrue(backup.isDirectory && backup.listFiles()!!.isNotEmpty(), "迁移备份应存在")
    }

    /** 场景 2：本插件旧版本（无 branch 标记）升级到本分支。 */
    @Test
    fun detectsLegacyAgentInstall() {
        val root = java.nio.file.Files.createTempDirectory("legacy").toFile()
        val ourDir = File(root, "HuHoBotPenguin").apply { mkdirs() }
        val ourConfig = File(ourDir, "config.yml")
        ourConfig.writeText("chat-format:\n  from-game: \"[游戏] {name}: {message}\"\nagent:\n  enabled: true\n")

        BranchMigration.flatYamlLoader = ::yamlLoader
        val migrated = BranchMigration.run(ourDir, ourConfig) { }
        assertTrue(migrated, "旧版本安装应被识别并写分支标记")
        assertTrue(ourConfig.readText().contains("id: agent"), "应写入 agent 分支标识")
    }

    /** 场景 3：全新安装不触发迁移。 */
    @Test
    fun freshInstallWithBranchMarkerSkips() {
        val root = java.nio.file.Files.createTempDirectory("fresh").toFile()
        val ourDir = File(root, "HuHoBotPenguin").apply { mkdirs() }
        val ourConfig = File(ourDir, "config.yml")
        ourConfig.writeText("branch:\n  id: agent\n  migrated-from: 'fresh-install'\n")
        BranchMigration.flatYamlLoader = ::yamlLoader
        assertEquals(false, BranchMigration.run(ourDir, ourConfig) { }, "已标记本分支的安装不得重复迁移")
    }
}
