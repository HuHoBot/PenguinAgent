package agent.tools;

import java.io.PrintStream;

/** Filters the SDK's direct System.out writes without hiding unrelated server output. */
public final class QqBotConsoleOutputFilter {
    private static final String SDK_PACKAGE_PREFIX = "io.github.kloping.qqbot.";
    private static PrintStream originalOutput;
    private static PackageFilteringPrintStream filteredOutput;

    private QqBotConsoleOutputFilter() { }

    public static synchronized void install() {
        if (filteredOutput != null) return;
        PrintStream current = System.out;
        PackageFilteringPrintStream replacement = new PackageFilteringPrintStream(current);
        System.setOut(replacement);
        originalOutput = current;
        filteredOutput = replacement;
    }

    public static synchronized void uninstall() {
        PackageFilteringPrintStream replacement = filteredOutput;
        if (replacement == null) return;
        replacement.flush();
        if (System.out == replacement && originalOutput != null) {
            System.setOut(originalOutput);
        }
        filteredOutput = null;
        originalOutput = null;
    }

    private static final class PackageFilteringPrintStream extends PrintStream {
        private final PrintStream delegate;

        private PackageFilteringPrintStream(PrintStream delegate) {
            super(delegate, true);
            this.delegate = delegate;
        }

        @Override
        public void write(int value) {
            if (!isBlockedCaller()) delegate.write(value);
        }

        @Override
        public void write(byte[] buffer, int offset, int length) {
            if (!isBlockedCaller()) delegate.write(buffer, offset, length);
        }

        @Override
        public void flush() {
            delegate.flush();
        }

        @Override
        public void close() {
            // System.out belongs to the host; do not close its underlying stream.
            flush();
        }

        @Override
        public boolean checkError() {
            return delegate.checkError();
        }

        private boolean isBlockedCaller() {
            for (StackTraceElement frame : Thread.currentThread().getStackTrace()) {
                if (frame.getClassName().startsWith(SDK_PACKAGE_PREFIX)) return true;
            }
            return false;
        }
    }
}
