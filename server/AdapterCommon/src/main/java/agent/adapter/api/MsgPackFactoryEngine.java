package agent.adapter.api;

import io.github.kloping.qqbot.api.v2.GroupMessageEvent;
import io.github.kloping.qqbot.entities.qqpd.User;
import io.github.kloping.qqbot.entities.qqpd.message.MessageAttachment;
import io.github.kloping.qqbot.entities.qqpd.message.RawMessage;
import io.github.kloping.qqbot.entities.qqpd.v2.Member;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Implements the existing Kotlin message-snapshot extension functions without changing their JVM entrypoints. */
public final class MsgPackFactoryEngine {
    private static final Pattern MENTION = Pattern.compile("<@!?[^>]+>");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    private MsgPackFactoryEngine() { }

    public static MsgPack toMsgPack(GroupMessageEvent event, int messageSequence) {
        RawMessage raw = event.getRawMessage();
        Member sender = event.getSender();
        User[] rawMentions = raw.getMentions();
        List<MsgPack.Mention> mentions = new ArrayList<>();
        if (rawMentions != null) {
            for (User user : rawMentions) {
                if (user != null) {
                    mentions.add(new MsgPack.Mention(user.getId(), null, orUnknown(user.getUsername()), null));
                }
            }
        }

        MessageAttachment[] rawAttachments = raw.getAttachments();
        List<MsgPack.Attachment> attachments = new ArrayList<>();
        if (rawAttachments != null) {
            for (MessageAttachment attachment : rawAttachments) {
                if (attachment == null) continue;
                attachments.add(new MsgPack.Attachment(
                    attachment.getId(), attachment.getFilename(), attachment.getUrl(),
                    attachment.getContent_type(), attachment.getSize(), attachment.getWidth(),
                    attachment.getHeight(), null
                ));
            }
        }

        return new MsgPack(
            orEmpty(raw.getId()), event.getGroupOpenId(), event.getGroupId(),
            new MsgPack.Sender(
                sender == null ? null : sender.getId(),
                sender == null ? null : sender.getOpenid(),
                sender == null ? "unknown" : orUnknown(sender.getUsername()),
                sender == null ? null : sender.getMemberRole()
            ),
            orEmpty(raw.getContent()), safeRawContent(raw, rawAttachments), raw.getTimestamp(), messageSequence,
            null, null, mentions, attachments
        );
    }

    public static MsgPack withCommand(MsgPack snapshot, String rawInvocation) {
        String invocation = trim(MENTION.matcher(rawInvocation).replaceAll(""));
        if (invocation.startsWith("/")) invocation = invocation.substring(1);
        invocation = trim(invocation);
        String[] parts = WHITESPACE.split(invocation, 2);
        String key = parts.length == 0 || isBlank(parts[0]) ? null : parts[0];
        String arguments = parts.length > 1 ? parts[1] : "";
        // The explicit data-class copy preserves all snapshot fields, including mention/attachment lists.
        return snapshot.copy(
            snapshot.getMessageId(), snapshot.getGroupOpenId(), snapshot.getGroupId(),
            snapshot.getSender(), snapshot.getContent(), snapshot.getRawContent(),
            snapshot.getTimestamp(), snapshot.getMessageSequence(), key, arguments,
            snapshot.getMentions(), snapshot.getAttachments()
        );
    }

    /** Match the SDK toString0 format without dereferencing optional MIME/ASR fields. */
    private static String safeRawContent(RawMessage raw, MessageAttachment[] attachments) {
        StringBuilder result = new StringBuilder().append(raw.getContent());
        if (attachments != null) {
            for (MessageAttachment attachment : attachments) {
                if (attachment == null) continue;
                String mime = attachment.getContent_type();
                String type = mime != null && mime.contains("voice") ? "voice"
                    : mime != null && mime.contains("image") ? "pic"
                    : mime != null && mime.contains("video") ? "video" : "file";
                result.append('[').append(type).append(':').append(attachment.getFilename());
                String asr = attachment.getAsr_refer_text();
                if ("voice".equals(type) && asr != null && !asr.isEmpty()) {
                    result.append('|').append(asr);
                }
                result.append(']');
            }
        }
        return result.toString();
    }

    private static String orEmpty(String value) { return value == null ? "" : value; }
    private static String orUnknown(String value) { return value == null ? "unknown" : value; }

    private static String trim(String text) {
        int start = 0;
        int end = text.length();
        while (start < end) {
            int codePoint = text.codePointAt(start);
            if (!isWhitespace(codePoint)) break;
            start += Character.charCount(codePoint);
        }
        while (end > start) {
            int codePoint = text.codePointBefore(end);
            if (!isWhitespace(codePoint)) break;
            end -= Character.charCount(codePoint);
        }
        return text.substring(start, end);
    }

    private static boolean isBlank(String text) {
        for (int index = 0; index < text.length();) {
            int codePoint = text.codePointAt(index);
            if (!isWhitespace(codePoint)) return false;
            index += Character.charCount(codePoint);
        }
        return true;
    }

    private static boolean isWhitespace(int codePoint) {
        return Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint);
    }
}
