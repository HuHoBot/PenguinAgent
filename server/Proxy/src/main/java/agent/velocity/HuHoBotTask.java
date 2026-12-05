package agent.velocity;

import agent.tools.Cancelable;
import com.velocitypowered.api.scheduler.ScheduledTask;

/** Retains the Velocity task adapter's constructor and cancel contract. */
public final class HuHoBotTask implements Cancelable {
    private final ScheduledTask task;

    public HuHoBotTask(ScheduledTask task) {
        this.task = task;
    }

    @Override
    public void cancel() {
        task.cancel();
    }
}
