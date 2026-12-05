package agent.bootstrap;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import okhttp3.Dns;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okhttp3.dnsoverhttps.DnsOverHttps;

/** TLS-authenticated bounded HTTP client: DNS results are used by the same socket, not re-resolved. */
public final class SafeHttp implements HttpTransport {
    private final OkHttpClient client;
    private final OkHttpClient probeClient;

    private SafeHttp(OkHttpClient client) {
        this.client = client;
        this.probeClient = client.newBuilder().callTimeout(3, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS).build();
    }

    public static SafeHttp create(String mode, String dohUrl, List<String> bootstrapIps) throws Exception {
        Dns resolver;
        if ("system".equalsIgnoreCase(mode)) {
            resolver = Dns.SYSTEM;
        } else if ("doh".equalsIgnoreCase(mode)) {
            HttpUrl url = safeUrl(dohUrl);
            List<InetAddress> pinnedIps = new ArrayList<>();
            for (String ip : bootstrapIps) {
                if (!ip.matches("[0-9.]{7,15}") && !ip.matches("[0-9a-fA-F:]{2,45}")) {
                    throw new SecurityException("DoH 引导地址必须是 IP 字面量");
                }
                InetAddress address = InetAddress.getByName(ip);
                if (!isPublicAddress(address)) throw new SecurityException("不接受私有 DoH 引导地址");
                pinnedIps.add(address);
            }
            if (pinnedIps.isEmpty()) throw new SecurityException("DoH 必须配置引导 IP");
            // The resolver's IP is used only as the socket destination. The HTTPS certificate
            // is still checked against the configured resolver hostname (no trust-all hooks).
            OkHttpClient bootstrapClient = new OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
                .dns(host -> {
                    if (!host.equals(url.host())) throw new UnknownHostException("未知 DoH 引导主机");
                    return pinnedIps;
                }).followRedirects(false).connectTimeout(3, TimeUnit.SECONDS)
                .readTimeout(5, TimeUnit.SECONDS).build();
            resolver = new DnsOverHttps.Builder().client(bootstrapClient).url(url)
                .bootstrapDnsHosts(pinnedIps).includeIPv6(true).build();
        } else {
            throw new IllegalArgumentException("DNS 模式必须是 system 或 doh");
        }
        Dns safeDns = host -> {
            List<InetAddress> addresses = resolver.lookup(host);
            if (addresses.isEmpty()) throw new UnknownHostException("DNS 无结果: " + host);
            for (InetAddress address : addresses) {
                // Reject the entire answer, not just the private record: prevents fallback to
                // poisoned addresses and OkHttp DNS rebinding between precheck and connect.
                if (!isPublicAddress(address)) throw new UnknownHostException("DNS 返回私有/保留地址: " + host);
            }
            return addresses;
        };
        return new SafeHttp(new OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
            .dns(safeDns).followRedirects(false)
            .followSslRedirects(false).retryOnConnectionFailure(false)
            .connectTimeout(5, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS).build());
    }

    public static HttpUrl safeUrl(String value) {
        // OkHttp normalizes dot segments while parsing, so reject encoded/relative
        // traversal in the ORIGINAL spelling before any URL normalization occurs.
        String rawPath = URI.create(value).getRawPath();
        if (rawPath == null || rawPath.contains("%") || rawPath.contains("\\")
                || Arrays.stream(rawPath.split("/", -1)).anyMatch(s -> s.equals(".") || s.equals(".."))) {
            throw new SecurityException("原始 URL 路径不允许转义或上级目录");
        }
        HttpUrl url = HttpUrl.parse(value);
        if (url == null || !url.isHttps() || url.port() != 443 || !url.username().isEmpty()
                || !url.password().isEmpty() || url.fragment() != null
                || !url.host().matches("[A-Za-z0-9.-]{4,253}") || !url.host().contains(".")
                || url.host().endsWith(".") || url.host().matches("[0-9.]+")) {
            throw new SecurityException("仅接受公开域名的 HTTPS:443 URL");
        }
        if (url.encodedPath().contains("%") || url.encodedPath().contains("\\")
                || url.pathSegments().stream().anyMatch(s -> s.equals(".") || s.equals(".."))) {
            throw new SecurityException("URL 路径不允许转义或上级目录");
        }
        return url;
    }

    /** A mirror base must be a hostname origin without a path or supplied query. */
    public static HttpUrl safeBase(String value) {
        HttpUrl url = safeUrl(value);
        if (!"/".equals(url.encodedPath()) || url.query() != null) {
            throw new SecurityException("镜像地址必须是 HTTPS 域名根路径");
        }
        return url;
    }

    public byte[] getBytes(String url, int maximum) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        download(url, output, maximum, 15_000);
        return output.toByteArray();
    }

    public void download(String address, OutputStream destination, long maximum, long timeoutMillis) throws IOException {
        if (timeoutMillis < 1 || timeoutMillis > 120_000) throw new IllegalArgumentException("下载超时配置无效");
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        HttpUrl url = safeUrl(address);
        for (int redirect = 0; redirect < 5; redirect++) {
            long remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
            if (remaining <= 0) throw new java.net.SocketTimeoutException("完整下载已超过限时");
            Request request = new Request.Builder().url(url).header("Accept-Encoding", "identity")
                .header("User-Agent", "PenguinAgent-Bootstrap/1").get().build();
            OkHttpClient timed = client.newBuilder().callTimeout(remaining, TimeUnit.MILLISECONDS).build();
            try (Response response = timed.newCall(request).execute()) {
                int status = response.code();
                if (status >= 300 && status < 400) {
                    String location = response.header("Location");
                    if (location == null) throw new IOException("下载重定向缺少目标");
                    String redirectPath = URI.create(location).getRawPath();
                    if (redirectPath != null && (redirectPath.contains("%") || redirectPath.contains("\\")
                            || Arrays.stream(redirectPath.split("/", -1))
                                .anyMatch(s -> s.equals(".") || s.equals("..")))) {
                        throw new SecurityException("重定向包含编码或目录回退");
                    }
                    HttpUrl resolved = url.resolve(location);
                    if (resolved == null) throw new IOException("无效的重定向地址");
                    HttpUrl next = safeUrl(resolved.toString());
                    if (!next.host().equals(url.host()) && !githubAssetRedirect(url, next)) {
                        throw new SecurityException("下载重定向跨越了未授权域名");
                    }
                    url = next;
                    continue;
                }
                if (status != 200) throw new IOException("下载源返回 HTTP " + status);
                ResponseBody body = response.body();
                if (body == null || body.contentLength() > maximum) throw new IOException("下载文件过大或为空");
                long count = 0;
                try (InputStream input = body.byteStream()) {
                    byte[] chunk = new byte[65536];
                    for (int n; (n = input.read(chunk)) >= 0;) {
                        count += n;
                        if (count > maximum) throw new IOException("下载流超过已签名的长度上限");
                        destination.write(chunk, 0, n);
                    }
                }
                return;
            }
        }
        throw new IOException("下载重定向过多");
    }

    public long latencyMillis(String address) {
        try {
            HttpUrl url = safeUrl(address);
            long start = System.nanoTime();
            Request request = new Request.Builder().url(url).head().build();
            try (Response response = probeClient.newCall(request).execute()) {
                return response.code() >= 200 && response.code() < 500
                    ? TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) : Long.MAX_VALUE;
            }
        } catch (Exception ignored) { return Long.MAX_VALUE; }
    }

    private static boolean githubAssetRedirect(HttpUrl previous, HttpUrl next) {
        return "github.com".equals(previous.host()) &&
            ("release-assets.githubusercontent.com".equals(next.host())
                || "objects.githubusercontent.com".equals(next.host()));
    }

    /** Deny RFC1918, loopback, link-local, CGNAT, documentation and other special-use IPs. */
    public static boolean isPublicAddress(InetAddress address) {
        byte[] bytes = address.getAddress();
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) return false;
        if (bytes.length == 16 && Arrays.equals(Arrays.copyOfRange(bytes, 0, 12),
                new byte[]{0, 0, 0, 0, 0, 0, 0, 0, 0, 0, (byte) 0xff, (byte) 0xff})) {
            return publicV4(Arrays.copyOfRange(bytes, 12, 16));
        }
        if (bytes.length == 4) return publicV4(bytes);
        if (bytes.length != 16) return false;
        int a = bytes[0] & 255, b = bytes[1] & 255, c = bytes[2] & 255;
        // Only globally routable unicast is accepted; block transition prefixes that could
        // tunnel private IPv4 as well as documentation and Teredo addresses.
        return (a & 0xe0) == 0x20 && !(a == 0x20 && b == 0x02)
            && !(a == 0x20 && b == 0x01 && c == 0 && bytes[3] == 0)
            && !(a == 0x20 && b == 0x01 && c == 0x0d && (bytes[3] & 255) == 0xb8);
    }

    private static boolean publicV4(byte[] bytes) {
        int a = bytes[0] & 255, b = bytes[1] & 255;
        return !(a == 0 || a == 10 || a == 127 || a >= 224 || (a == 169 && b == 254)
            || (a == 172 && b >= 16 && b <= 31) || (a == 192 && b == 168)
            || (a == 100 && b >= 64 && b <= 127) || (a == 198 && (b == 18 || b == 19))
            || (a == 192 && b == 0 && (bytes[2] & 255) == 0)
            || (a == 192 && b == 0 && (bytes[2] & 255) == 2)
            || (a == 198 && b == 51 && (bytes[2] & 255) == 100)
            || (a == 203 && b == 0 && (bytes[2] & 255) == 113));
    }
}
