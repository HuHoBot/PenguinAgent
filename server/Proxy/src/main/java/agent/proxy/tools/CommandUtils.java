package agent.proxy.tools;

/** Parses Redis command routing syntax without altering the command's later colons. */
public final class CommandUtils {
    /** The old Kotlin object exposed this singleton field to JVM callers. */
    public static final CommandUtils INSTANCE = new CommandUtils();

    private CommandUtils() { }

    public ParsedCommand splitCommand(String rawCommand) {
        int separator = rawCommand.indexOf(':');
        if (separator < 0) return new ParsedCommand(null, rawCommand);
        String serverName = trim(rawCommand.substring(0, separator));
        if (serverName.isEmpty()) return new ParsedCommand(null, rawCommand);
        return new ParsedCommand(serverName, trimLeading(rawCommand.substring(separator + 1)));
    }

    private static String trim(String value) {
        return trimLeading(trimTrailing(value));
    }

    private static String trimLeading(String value) {
        int index = 0;
        while (index < value.length()) {
            int cp = value.codePointAt(index);
            if (!whitespace(cp)) break;
            index += Character.charCount(cp);
        }
        return value.substring(index);
    }

    private static String trimTrailing(String value) {
        int end = value.length();
        while (end > 0) {
            int cp = value.codePointBefore(end);
            if (!whitespace(cp)) break;
            end -= Character.charCount(cp);
        }
        return value.substring(0, end);
    }

    private static boolean whitespace(int cp) {
        return Character.isWhitespace(cp) || Character.isSpaceChar(cp);
    }
}
