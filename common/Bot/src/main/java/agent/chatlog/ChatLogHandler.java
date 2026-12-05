package agent.chatlog;

/** Platform provider for recent public-chat results, shared across Bukkit and the bot core. */
public interface ChatLogHandler {
    boolean handle(String groupOpenId, String playerFilter, int page, ChatLogReply reply);
}
