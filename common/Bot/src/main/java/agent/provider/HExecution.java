package agent.provider;

import java.util.concurrent.CompletableFuture;

/** Result of a platform command, with support for executing another command. */
public interface HExecution {
    String getRawString();

    CompletableFuture<HExecution> execute(String command);
}
