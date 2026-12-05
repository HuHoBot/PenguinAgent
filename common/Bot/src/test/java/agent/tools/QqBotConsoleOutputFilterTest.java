package agent.tools;

import io.github.kloping.qqbot.OutputProbe;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

public class QqBotConsoleOutputFilterTest {
    @Test public void onlySdkCallersAreHiddenAndOriginalStreamIsRestored() throws Exception {
        PrintStream original = System.out;
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        PrintStream capture = new PrintStream(data, true, "UTF-8");
        try {
            System.setOut(capture);
            QqBotConsoleOutputFilter.install();
            PrintStream filter = System.out;
            QqBotConsoleOutputFilter.install();
            assertSame(filter, System.out);
            System.out.print("server message");
            OutputProbe.writeToConsole();
            System.out.flush();
            QqBotConsoleOutputFilter.uninstall();
            QqBotConsoleOutputFilter.uninstall();
            assertSame(capture, System.out);
            assertEquals("server message", new String(data.toByteArray(), StandardCharsets.UTF_8));
        } finally {
            QqBotConsoleOutputFilter.uninstall();
            System.setOut(original);
            capture.close();
        }
    }
}
