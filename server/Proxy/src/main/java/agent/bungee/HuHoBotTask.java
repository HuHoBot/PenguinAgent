package agent.bungee;

import agent.tools.Cancelable;
import net.md_5.bungee.api.scheduler.ScheduledTask;

/** Retains the Bungee task adapter's constructor and cancel contract. */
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
