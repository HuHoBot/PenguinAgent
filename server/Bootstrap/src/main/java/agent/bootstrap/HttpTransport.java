package agent.bootstrap;

import java.io.IOException;
import java.io.OutputStream;

/** Minimal test seam. Production always supplies SafeHttp with TLS and filtered DNS. */
public interface HttpTransport {
    byte[] getBytes(String url, int maximum) throws IOException;
    void download(String address, OutputStream destination, long maximum, long timeoutMillis) throws IOException;
    long latencyMillis(String address);
}
