package agent.adapter.config

import agent.provider.AdminMode
import java.io.ByteArrayInputStream
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith

class YamlConfigTest {
    @Test
    fun firstInitializationCopiesCommentedDefaultWithoutRewritingIt() {
        val file = Files.createTempDirectory("adapter-config-copy").resolve("nested/config.yml").toFile()
        val original = "# keep this comment\nbot:\n  app-id: '123'\n  name: Penguin\n"
        var requested = 0
        val config = YamlConfig(file = file, defaultPort = 19132, logger = {})

        config.initialize {
            requested++
            ByteArrayInputStream(original.toByteArray(Charsets.UTF_8))
        }
        assertEquals(1, requested)
        assertEquals(original, file.readText(Charsets.UTF_8))
        assertEquals("123", config.botAppId())
        assertEquals("Penguin", config.serverName())
        assertEquals(19132, config.motd().serverPort)

        config.initialize { error("The existing file must not request the bundled default") }
        assertEquals(1, requested)
        assertEquals(original, file.readText(Charsets.UTF_8))

        val missing = YamlConfig(file.parentFile.resolve("missing.yml"), 19132) {}
        assertFailsWith<IllegalStateException> { missing.initialize { null } }
        assertFalse(missing.file.exists())
    }

    @Test
    fun missingKeysUseOriginalTypedDefaults() {
        val file = Files.createTempFile("adapter-config-defaults", ".yml").toFile()
        file.writeText("{}\n", Charsets.UTF_8)
        val config = YamlConfig(file = file, defaultPort = 25565, logger = {})
        config.initialize { error("The config file already exists") }

        assertEquals("", config.botAppId())
        assertEquals("", config.botSecret())
        assertEquals("HuHoBot", config.botName())
        assertEquals("HuHoBot", config.serverName())
        assertEquals(emptyList(), config.groupOpenIds())
        assertTrue(config.suppressQqBotConsoleOutput())
        assertFalse(config.redisEnabled())
        assertEquals("localhost", config.redisHost())
        assertEquals(6379, config.redisPort())
        assertNull(config.redisPassword())
        assertEquals("HuHoBotChannel", config.redisChannel())
        assertEquals("[游戏] {message}", config.chatFormat().fromGame)
        assertTrue(config.chatFormat().postChat)
        assertTrue(config.playerEventFormat().joinEnabled)
        assertEquals(mapOf("queryOnline" to "online.md"), config.markdownFiles())
        assertEquals(25565, config.motd().serverPort)
        assertFalse(config.motd().postImg)
        assertEquals("whitelist add {name}", config.whiteList().addCommand)
        assertEquals(AdminMode.BOTH, config.adminMode())
        assertTrue(config.commandSwitches().isEmpty())
        assertTrue(config.customCommands().isEmpty())
        assertNull(config.auditBaseUrl())
    }

    @Test
    fun reloadReplacesTheParsedSnapshotWithoutChangingTheFile() {
        val file = Files.createTempFile("adapter-config-reload", ".yml").toFile()
        file.writeText("bot:\n  name: First\nredis:\n  port: 6378\n", Charsets.UTF_8)
        val config = YamlConfig(file = file, defaultPort = 19132, logger = {})
        config.initialize { error("The config file already exists") }
        assertEquals("First", config.botName())
        assertEquals(6378, config.redisPort())

        val updated = """# keep user formatting
bot:
  name: Second
  groups: [g1, g2]
  suppress-console-output: "false"
redis:
  enabled: 1
  port: invalid
  password: ""
markdown:
  queryOnline: custom.md
  extra: "other.md"
commands:
  allow: "false"
  typo: "FALSE"
admin:
  mode: config
"""
        file.writeText(updated, Charsets.UTF_8)
        config.reload()

        assertEquals("Second", config.botName())
        assertEquals(listOf("g1", "g2"), config.groupOpenIds())
        assertFalse(config.suppressQqBotConsoleOutput())
        assertTrue(config.redisEnabled())
        assertEquals(6379, config.redisPort())
        assertNull(config.redisPassword())
        assertEquals(mapOf("queryOnline" to "custom.md", "extra" to "other.md"), config.markdownFiles())
        assertEquals(mapOf("allow" to false, "typo" to true), config.commandSwitches())
        assertEquals(AdminMode.CONFIG, config.adminMode())
        assertEquals(updated, file.readText(Charsets.UTF_8))
    }

    @Test
    fun malformedCustomCommandsAreIgnoredAndReported() {
        val file = Files.createTempFile("adapter-config-commands", ".yml").toFile()
        file.writeText("""custom-commands:
  - key: "  "
    command: say hidden
  - key: no-command
  - not-a-map
  - key: greet
    command: " say {params} "
    permission: 2
  - key: fallback
    command: say fallback
    permission: invalid
""", Charsets.UTF_8)
        val warnings = mutableListOf<String>()
        val config = YamlConfig(file = file, defaultPort = 19132, logger = { warnings.add(it) })
        config.initialize { error("The config file already exists") }

        val commands = config.customCommands()
        assertEquals(listOf("greet", "fallback"), commands.map { it.key })
        assertEquals("say {params}", commands[0].command)
        assertEquals(2, commands[0].permission)
        assertEquals(0, commands[1].permission)
        assertTrue(commands.all { it.pushMenu })
        assertEquals(2, warnings.size)
        assertTrue(warnings.all { "忽略缺少 key 或 command" in it })
    }

    @Test
    fun untrustedYamlTagsAndOversizedFilesFailWithoutLosingLoadedSettings() {
        val file = Files.createTempFile("adapter-config-safe", ".yml").toFile()
        file.writeText("bot:\n  name: SafeName\n", Charsets.UTF_8)
        val config = YamlConfig(file, 19132) {}
        config.initialize { error("already exists") }

        file.writeText("arbitrary: !!java.util.Date '2026-01-01'\n", Charsets.UTF_8)
        assertFailsWith<RuntimeException> { config.reload() }
        assertEquals("SafeName", config.botName())

        file.writeBytes(ByteArray(2 * 1024 * 1024 + 1))
        assertFailsWith<IllegalArgumentException> { config.reload() }
        assertEquals("SafeName", config.botName())
        file.writeText("bot:\n  name: Recovered\n", Charsets.UTF_8)
        config.reload()
        assertEquals("Recovered", config.botName())
    }
}
