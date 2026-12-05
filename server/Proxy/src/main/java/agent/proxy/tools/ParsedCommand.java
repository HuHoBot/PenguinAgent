package agent.proxy.tools;

import java.util.Objects;

/** A proxy command's optional target server and unmodified executable command. */
public final class ParsedCommand {
    private final String serverName;
    private final String command;

    public ParsedCommand(String serverName, String command) {
        this.serverName = serverName;
        this.command = Objects.requireNonNull(command, "command");
    }

    public String getServerName() { return serverName; }
    public String getCommand() { return command; }
    public String component1() { return serverName; }
    public String component2() { return command; }
    public ParsedCommand copy(String serverName, String command) { return new ParsedCommand(serverName, command); }

    /** Keep the Kotlin data class's JVM default-copy method for existing bytecode callers. */
    public static ParsedCommand copy$default(ParsedCommand original, String serverName, String command,
                                             int mask, Object marker) {
        if ((mask & 1) != 0) serverName = original.serverName;
        if ((mask & 2) != 0) command = original.command;
        return original.copy(serverName, command);
    }

    @Override
    public boolean equals(Object value) {
        if (this == value) return true;
        if (!(value instanceof ParsedCommand)) return false;
        ParsedCommand that = (ParsedCommand) value;
        return Objects.equals(serverName, that.serverName) && command.equals(that.command);
    }

    @Override
    public int hashCode() {
        return (serverName == null ? 0 : serverName.hashCode()) * 31 + command.hashCode();
    }

    @Override
    public String toString() {
        return "ParsedCommand(serverName=" + serverName + ", command=" + command + ')';
    }
}
