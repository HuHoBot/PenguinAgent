package io.github.kloping.qqbot;

/** Mimics a direct SDK console write, so the filter test exercises its stack-origin check. */
public final class OutputProbe {
    private OutputProbe() { }

    public static void writeToConsole() {
        System.out.print("SDK output must be hidden");
    }
}
