package agent.proxy.tools

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class CommandUtilsTest {
    @Test fun routesOnlyWhenServerPrefixIsNonBlank() {
        assertEquals(ParsedCommand(null, "say hello"), CommandUtils.INSTANCE.splitCommand("say hello"))
        assertEquals(ParsedCommand(null, "  : say hello"), CommandUtils.INSTANCE.splitCommand("  : say hello"))
        assertEquals(ParsedCommand("hub", "say a:b  "), CommandUtils.INSTANCE.splitCommand("hub:   say a:b  "))
        assertEquals(ParsedCommand("hub", ""), CommandUtils.INSTANCE.splitCommand("hub:"))
    }

    @Test fun trimsUnicodeWhitespaceAroundServerAndBeforeCommandOnly() {
        val parsed = CommandUtils.INSTANCE.splitCommand("\u00a0\u3000hub\u2003:\u2003 /say a:b \u3000")
        assertEquals("hub", parsed.serverName)
        assertEquals("/say a:b \u3000", parsed.command)
    }

    @Test fun dataClassJvmShapeStaysUsableFromExistingPlugins() {
        val command = ParsedCommand("lobby", "say hello")
        assertEquals("lobby", command.component1())
        assertEquals("say hello", command.component2())
        assertEquals(command, ParsedCommand("lobby", "say hello"))
        assertEquals(command.hashCode(), ParsedCommand("lobby", "say hello").hashCode())
        assertNotEquals(command, command.copy("survival", "say hello"))
        assertEquals("ParsedCommand(serverName=lobby, command=say hello)", command.toString())
        val copyDefault = ParsedCommand::class.java.getMethod(
            "copy\$default", ParsedCommand::class.java, String::class.java, String::class.java,
            Int::class.javaPrimitiveType!!, Any::class.java
        )
        assertEquals(ParsedCommand("lobby", "other"),
            copyDefault.invoke(null, command, null, "other", 1, null))
        assertNull(CommandUtils.INSTANCE.splitCommand("say hi").serverName)
    }
}
