package agent.state

import java.nio.file.Files
import kotlin.test.*

class DataLayoutTest {
    @Test fun legacyStateMovesUnderDataAndConflictsAreNeverOverwritten() {
        val root=Files.createTempDirectory("penguin-data-layout").toFile()
        root.resolve("command-state.ini").writeText("legacy-state")
        root.resolve("permission-groups.yml").writeText("groups: []")
        root.resolve("groups/old/config.yml").apply { parentFile.mkdirs(); writeText("old group") }
        root.resolve("groups/current/config.yml").apply { parentFile.mkdirs(); writeText("root copy") }
        root.resolve("data/groups/current/config.yml").apply { parentFile.mkdirs(); writeText("newer data copy") }
        root.resolve("addons/data/example/kv.properties").apply { parentFile.mkdirs(); writeText("x=1") }

        DataLayout.migrate(root)
        val data=root.resolve("data")
        assertEquals("legacy-state",data.resolve("command-state.ini").readText())
        assertEquals("groups: []",data.resolve("permission-groups.yml").readText())
        assertEquals("old group",data.resolve("groups/old/config.yml").readText())
        assertEquals("newer data copy",data.resolve("groups/current/config.yml").readText())
        assertEquals("root copy",root.resolve("groups/current/config.yml").readText())
        assertEquals("x=1",data.resolve("addons/data/example/kv.properties").readText())
        DataLayout.migrate(root)
        assertEquals("newer data copy",data.resolve("groups/current/config.yml").readText())
    }
    @Test fun migratedMarkdownIsReadThroughTheSameDataPath() {
        val root=Files.createTempDirectory("markdown-data-layout").toFile()
        root.resolve("Markdown/online.md").apply { parentFile.mkdirs();writeText("服主自定义模板") }
        DataLayout.migrate(root)
        val provider=object:agent.provider.ConfigProvider {
            override fun getConfigFile()=root.resolve("config.yml")
            override fun getBotName()="fixture"
            override fun getPlatform()="test"
            override fun getPluginVersion()="1.23"
            override fun getChatFormat()=agent.provider.ChatFormat("", "", false, "")
            override fun getMotd()=agent.provider.Motd("",0,"","",false,false)
        }
        assertEquals("服主自定义模板",provider.getMarkdown("queryOnline"))
        assertFalse(root.resolve("Markdown/online.md").exists())
    }

    @Test fun oldDatabaseJournalCannotAttachToANewerDestinationDatabase() {
        val root=Files.createTempDirectory("sqlite-data-conflict").toFile()
        root.resolve("storage.db").writeText("old database")
        root.resolve("storage.db-wal").writeText("old WAL")
        root.resolve("data/storage.db").apply { parentFile.mkdirs();writeText("new database") }
        DataLayout.migrate(root)
        assertEquals("new database",root.resolve("data/storage.db").readText())
        assertEquals("old WAL",root.resolve("storage.db-wal").readText())
        assertFalse(root.resolve("data/storage.db-wal").exists())
    }

    @Test fun destinationSymlinkCannotRedirectMigrationOutsideData() {
        val root = Files.createTempDirectory("data-layout-destination-link").toFile()
        val outside = Files.createTempDirectory("data-layout-external").toFile()
        outside.resolve("untouched.txt").writeText("keep")
        root.resolve("groups/legacy/config.yml").apply { parentFile.mkdirs(); writeText("legacy") }
        root.resolve("data").mkdirs()
        Files.createSymbolicLink(root.resolve("data/groups").toPath(), outside.toPath())

        DataLayout.migrate(root)
        assertEquals("legacy", root.resolve("groups/legacy/config.yml").readText())
        assertEquals("keep", outside.resolve("untouched.txt").readText())
        assertFalse(outside.resolve("legacy/config.yml").exists())
    }

    @Test fun sourceSymlinkInDirectoryMergeRemainsInPlace() {
        val root = Files.createTempDirectory("data-layout-source-link").toFile()
        val outside = Files.createTempFile("data-layout-external", ".yml").toFile()
        outside.writeText("external")
        root.resolve("groups").mkdirs()
        Files.createSymbolicLink(root.resolve("groups/linked.yml").toPath(), outside.toPath())
        root.resolve("groups/plain.yml").writeText("move safely")
        root.resolve("data/groups/existing.yml").apply { parentFile.mkdirs(); writeText("keep") }

        DataLayout.migrate(root)
        assertTrue(Files.isSymbolicLink(root.resolve("groups/linked.yml").toPath()))
        assertFalse(root.resolve("data/groups/linked.yml").exists())
        assertEquals("external", outside.readText())
        assertEquals("move safely", root.resolve("data/groups/plain.yml").readText())
        assertEquals("keep", root.resolve("data/groups/existing.yml").readText())
    }

    @Test fun missingDestinationCannotCarryNestedSourceSymlinkIntoData() {
        val root = Files.createTempDirectory("data-layout-new-directory").toFile()
        val outside = Files.createTempFile("data-layout-linked-content", ".yml").toFile()
        outside.writeText("untouched")
        root.resolve("groups/legacy/config.yml").apply { parentFile.mkdirs(); writeText("move safely") }
        val link = root.resolve("groups/legacy/external.yml").toPath()
        Files.createSymbolicLink(link, outside.toPath())
        assertFalse(root.resolve("data/groups").exists())

        DataLayout.migrate(root)
        DataLayout.migrate(root)
        assertEquals("move safely", root.resolve("data/groups/legacy/config.yml").readText())
        assertFalse(Files.isSymbolicLink(root.resolve("data/groups/legacy/external.yml").toPath()))
        assertTrue(Files.isSymbolicLink(link))
        assertTrue(root.resolve("groups/legacy").isDirectory)
        assertEquals("untouched", outside.readText())
    }

    @Test fun looseAddonsHandleUppercaseExtensionsAndSkipEmptyBaseWithoutStopping() {
        val root = Files.createTempDirectory("data-layout-loose-addons").toFile()
        val addons = root.resolve("addons").apply { mkdirs() }
        addons.resolve(".js").writeText("invalid filename")
        addons.resolve("Foo.JS").writeText("print('valid')")
        addons.resolve("Later.lua").writeText("print('later')")

        DataLayout.migrate(root)
        assertEquals("invalid filename", addons.resolve(".js").readText())
        assertEquals("print('valid')", addons.resolve("Foo/main.js").readText())
        assertTrue(addons.resolve("Foo/metadata.yaml").readText().contains("entry: main.js"))
        assertEquals("print('later')", addons.resolve("Later/main.lua").readText())
        assertFalse(addons.resolve("Foo.JS").isDirectory)
    }
}
