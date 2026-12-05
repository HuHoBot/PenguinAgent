package agent.adapter.api

import io.github.kloping.qqbot.api.v2.GroupMessageEvent
import io.github.kloping.qqbot.entities.qqpd.User
import io.github.kloping.qqbot.entities.qqpd.message.MessageAttachment
import io.github.kloping.qqbot.entities.qqpd.message.RawMessage
import io.github.kloping.qqbot.entities.qqpd.v2.Member
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class MsgPackFactoryTest {
    private fun event(raw: RawMessage, sender: Member?): GroupMessageEvent =
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(GroupMessageEvent::class.java)) { _, method, _ ->
            when (method.name) {
                "getRawMessage" -> raw
                "getSender" -> sender
                "getGroupOpenId" -> "group-open"
                "getGroupId" -> "group-id"
                else -> error("Unexpected SDK call: ${method.name}")
            }
        } as GroupMessageEvent

    @Test
    fun copiesSdkFieldsAndKeepsSnapshotIndependentOfSdkChanges() {
        val mention = User().apply { setId("mentioned"); setUsername(null) }
        val attachment = MessageAttachment().apply {
            setId("image-id"); setFilename("image.png"); setContent_type("image/png")
            setUrl("https://example.com/image.png"); setSize(10); setWidth(2); setHeight(3)
            setAsr_refer_text("not exposed")
        }
        val raw = RawMessage().apply {
            setId("msg-id"); setContent("hello"); setTimestamp("2026-01-01T00:00:00Z")
            setMentions(arrayOf(mention)); setAttachments(arrayOf(attachment))
        }
        val sender = Member().apply {
            setId("sender-id"); setOpenid("sender-open"); setUsername("Alice"); setMemberRole("ADMIN")
        }
        val snapshot = event(raw, sender).toMsgPack(7)

        assertEquals("msg-id", snapshot.messageId)
        assertEquals("group-open", snapshot.groupOpenId)
        assertEquals("group-id", snapshot.groupId)
        assertEquals("sender-id", snapshot.sender.id)
        assertEquals("sender-open", snapshot.sender.openId)
        assertEquals("Alice", snapshot.sender.username)
        assertEquals("ADMIN", snapshot.sender.role)
        assertEquals("hello", snapshot.content)
        assertEquals("hello[pic:image.png]", snapshot.rawContent)
        assertEquals("2026-01-01T00:00:00Z", snapshot.timestamp)
        assertEquals(7, snapshot.messageSequence)
        assertEquals("mentioned", snapshot.mentions.single().id)
        assertEquals("unknown", snapshot.mentions.single().username)
        assertEquals("image-id", snapshot.attachments.single().id)
        assertEquals("image/png", snapshot.attachments.single().contentType)
        assertEquals(10, snapshot.attachments.single().size)
        assertEquals(2, snapshot.attachments.single().width)
        assertEquals(3, snapshot.attachments.single().height)
        assertNull(snapshot.attachments.single().asrReferText)

        sender.setUsername("Changed")
        mention.setUsername("Changed")
        attachment.setFilename("changed.png")
        assertEquals("Alice", snapshot.sender.username)
        assertEquals("unknown", snapshot.mentions.single().username)
        assertEquals("image.png", snapshot.attachments.single().filename)
    }

    @Test
    fun handlesNullSdkFieldsAndOnlyCopiesCommandFields() {
        val raw = RawMessage().apply {
            setId(null); setContent(null); setMentions(null); setAttachments(null)
        }
        val snapshot = event(raw, null).toMsgPack(9)
        assertEquals("", snapshot.messageId)
        assertEquals("", snapshot.content)
        assertEquals("null", snapshot.rawContent)
        assertEquals("unknown", snapshot.sender.username)
        assertNull(snapshot.sender.openId)
        assertEquals(emptyList(), snapshot.mentions)
        assertEquals(emptyList(), snapshot.attachments)
        assertNull(snapshot.commandKey)
        assertNull(snapshot.commandArguments)

        val command = snapshot.withCommand("  <@!123>  /say   hello  world ")
        assertEquals("say", command.commandKey)
        assertEquals("hello  world", command.commandArguments)
        assertSame(snapshot.mentions, command.mentions)
        assertSame(snapshot.attachments, command.attachments)
        assertEquals(snapshot.messageSequence, command.messageSequence)
        assertNull(snapshot.commandKey)
        assertEquals("/reload", snapshot.withCommand("//reload now").commandKey)
        assertNull(snapshot.withCommand("<@user> /").commandKey)
        assertEquals("", snapshot.withCommand("<@user> /").commandArguments)
    }

    @Test
    fun incompleteVoiceAndUnknownAttachmentsCannotBreakMessageDelivery() {
        val voice = MessageAttachment().apply {
            setFilename("voice.silk"); setContent_type("voice")
            setAsr_refer_text(null)
        }
        val missingType = MessageAttachment().apply {
            setFilename("unknown.bin"); setContent_type(null)
        }
        val raw = RawMessage().apply {
            setContent("voice here"); setAttachments(arrayOf(voice, missingType))
        }
        val snapshot = event(raw, null).toMsgPack(1)
        assertEquals("voice here[voice:voice.silk][file:unknown.bin]", snapshot.rawContent)
        assertEquals(2, snapshot.attachments.size)
        voice.setAsr_refer_text("recognized words")
        assertEquals("voice here[voice:voice.silk|recognized words][file:unknown.bin]",
            event(raw, null).toMsgPack(2).rawContent)
    }

    @Test
    fun preservesKotlinTopLevelExtensionJvmMethods() {
        val extensions = Class.forName("agent.adapter.api.MsgPackFactoryKt")
        assertEquals(MsgPack::class.java,
            extensions.getMethod("toMsgPack", GroupMessageEvent::class.java, Int::class.javaPrimitiveType!!).returnType)
        assertEquals(MsgPack::class.java,
            extensions.getMethod("withCommand", MsgPack::class.java, String::class.java).returnType)
    }
}
