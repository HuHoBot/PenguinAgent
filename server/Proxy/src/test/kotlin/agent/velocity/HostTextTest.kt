package agent.velocity

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** Fake host API: only its name and reflective text(String) factory matter. */
class Component private constructor(val content: String) {
    companion object {
        @JvmStatic
        fun text(content: String): Component = Component(content)
    }
}

class HostTextTest {
    private class FakeRecipient {
        var delivered: Component? = null
        var wrongOverloadCalls = 0

        fun sendMessage(component: Component) {
            delivered = component
        }

        fun sendMessage(message: String) {
            wrongOverloadCalls++
        }

        fun sendMessage(message: Any) {
            wrongOverloadCalls++
        }

        fun sendMessage(component: Component, source: String) {
            wrongOverloadCalls++
        }
    }

    @Test
    fun selectsHostComponentOverOtherSendMessageOverloadsAndDeliversOriginalText() {
        val recipient = FakeRecipient()
        val text = "§a你好\nsecond line"

        HostText.send(recipient, text)

        assertEquals(text, assertNotNull(recipient.delivered).content)
        assertEquals(0, recipient.wrongOverloadCalls)
    }

    @Test
    fun createsAComponentForEachMessageIncludingEmptyText() {
        val recipient = FakeRecipient()
        assertNull(recipient.delivered)

        HostText.send(recipient, "first")
        assertEquals("first", assertNotNull(recipient.delivered).content)
        HostText.send(recipient, "")
        assertEquals("", assertNotNull(recipient.delivered).content)
        assertEquals(0, recipient.wrongOverloadCalls)
    }
}
