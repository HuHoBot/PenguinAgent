package agent.forge;

import agent.QClient;

/** 游戏事件 → QQ 互通管线（Forge），格式口径与 Spigot 版一致。 */
public final class GameEvents {
    private GameEvents() {}

    public static void onJoin(HuHoBotForgeMod bot, String playerName) {
        var fmt = bot.getPlayerEventFormat();
        if (!fmt.getJoinEnabled() && !fmt.getAlwaysForward()) return;
        if (QClient.INSTANCE.getStarter() != null) QClient.INSTANCE.broadcastPlayerJoin(playerName);
    }

    public static void onQuit(HuHoBotForgeMod bot, String playerName) {
        var fmt = bot.getPlayerEventFormat();
        if (!fmt.getQuitEnabled() && !fmt.getAlwaysForward()) return;
        if (QClient.INSTANCE.getStarter() != null) QClient.INSTANCE.broadcastPlayerQuit(playerName);
    }

    public static void onChat(HuHoBotForgeMod bot, String playerName, String raw) {
        var fmt = bot.getChatFormat();
        String message = raw;
        if (!fmt.getStartWith().isEmpty() && !message.startsWith(fmt.getStartWith())) return;
        if (!fmt.getStartWith().isEmpty()) message = message.substring(fmt.getStartWith().length());
        if (fmt.getStripColourCodes()) {
            message = message.replaceAll("§.", "").replaceAll("&[0-9a-fk-orA-FK-OR]", "");
        }
        if (message.isBlank()) return;
        if (QClient.INSTANCE.getStarter() != null) QClient.INSTANCE.broadcastGameMessage(playerName, message);
    }
}
