package agent.tools;

/** Handle for a scheduled or asynchronous task. */
public interface Cancelable {
    void cancel();
}
