package agent.state

import agent.update.FetchRoutes
import agent.update.ReleasePolicy
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SimpleYamlEngineTest {
    @Test fun roundTripNestedStateWithCommentsAndQuotedScalars() {
        val file = Files.createTempDirectory("penguin-java-state").resolve("state.yml").toFile()
        val groups: List<Any?> = listOf(
            linkedMapOf("name" to "builders", "members" to listOf("alice", "bob"), "admin" to false),
            linkedMapOf("name" to "ops", "members" to listOf("staff"), "admin" to true)
        )
        val original: Map<String, Any?> = linkedMapOf(
            "groups" to groups,
            "flag" to "true",
            "notes" to "password: keep # comment",
            "empty" to emptyList<String>()
        )
        SimpleYaml.write(file, original, listOf("运行状态，请勿删除"))
        assertEquals(original, SimpleYaml.read(file))
        val parsed = SimpleYaml.parse("\uFEFFmessage: 'example # quoted' # actual comment\nnumber: 2147483648\n")
        assertEquals("example # quoted", parsed["message"])
        assertEquals(2147483648L, parsed["number"])
    }

    @Test fun reservedScalarStringsAndNestedCollectionsSurviveDiskRoundTrip() {
        val file = Files.createTempFile("penguin-roundtrip", ".yml").toFile()
        val payload: Map<String, Any?> = linkedMapOf(
            "tasks" to listOf(linkedMapOf<String, Any?>(
                "members" to listOf("alice", "bob"),
                "metadata" to linkedMapOf("active" to true),
                "message" to "null"
            )),
            "strings" to listOf("null", "~", "[]", "{}", "true", "[a, b]", "'quoted'"),
            "controls" to "line1\r\n\tline2"
        )
        SimpleYaml.write(file, payload)
        assertEquals(payload, SimpleYaml.read(file))
    }

    @Test fun rejectsDuplicateKeysUnsupportedRootsAndExcessiveFiles() {
        assertFailsWith<IllegalArgumentException> { SimpleYaml.parse("key: first\nkey: second\n") }
        assertFailsWith<IllegalArgumentException> { SimpleYaml.parse("- unexpected\n") }
        val tooLarge = Files.createTempFile("penguin-large-yaml", ".yml").toFile()
        tooLarge.writeBytes(ByteArray(2 * 1024 * 1024 + 1))
        assertFailsWith<IllegalArgumentException> { SimpleYaml.read(tooLarge) }
    }

    @Test fun groupNamesStayIsolatedByOpenIdAndNewGroupsAreStale() {
        val first = "test-open-id-${System.nanoTime()}"
        val second = "test-open-id-${System.nanoTime()}-other"
        assertTrue(GroupDirectory.isStale(first))
        GroupDirectory.put(first, "Builders")
        GroupDirectory.put(second, "Staff")
        assertEquals("Builders", GroupDirectory.nameOf(first))
        assertTrue(first in GroupDirectory.knownOpenIds())
        assertEquals("Staff", GroupDirectory.snapshot()[second])
        assertFalse(GroupDirectory.isStale(first))
        GroupDirectory.markAdded(first)
        assertNull(GroupDirectory.nameOf(first))
        assertTrue(GroupDirectory.isStale(first))
    }

    @Test fun versionAndDownloadPoliciesRemainStrict() {
        assertEquals(0, ReleasePolicy.compare("1.23", "1.23.0"))
        assertEquals(-1, ReleasePolicy.compare("1.23.1-rc.2", "1.23.1-rc.10"))
        assertNull(ReleasePolicy.compare("1.9223372036854775808", "1.0"))
        assertTrue(ReleasePolicy.needs("1.22", "1.23", "1.23.0"))
        assertFalse(ReleasePolicy.needs("1.24", "1.23", "1.23"))
        val asset = "https://github.com/HuHoBot/PenguinAgent/releases/download/v1/plugin.jar"
        assertTrue(FetchRoutes.releaseAsset(asset))
        assertFalse(FetchRoutes.releaseAsset("https://github.com@other.example/HuHoBot/PenguinAgent/releases/download/v1/plugin.jar"))
        assertEquals(listOf("https://example.com/x"), FetchRoutes.candidates("https://example.com/x"))
    }
}
