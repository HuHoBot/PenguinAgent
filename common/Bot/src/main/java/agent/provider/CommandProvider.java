package agent.provider;

import java.util.concurrent.CompletableFuture;

/** Platform-native command execution, without HuHoBot custom-command routing. */
public interface CommandProvider {
    CompletableFuture<HExecution> dispatchCommand(String command);
}
