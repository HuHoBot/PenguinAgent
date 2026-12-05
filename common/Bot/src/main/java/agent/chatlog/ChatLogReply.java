package agent.chatlog;

/** Sends a chat-log result back to the requesting QQ group. */
public interface ChatLogReply {
    void image(byte[] png, String caption);

    void text(String message);

    void busy();

    void outOfRange(int page, int totalPages);

    void failed(String message);
}
