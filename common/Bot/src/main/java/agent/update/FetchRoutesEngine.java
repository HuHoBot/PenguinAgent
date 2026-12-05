package agent.update;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;

/** Route only explicitly recognized GitHub hosts; the original URL is always first. */
public final class FetchRoutesEngine {
    private FetchRoutesEngine() {
    }

    public static List<String> candidates(String address) {
        URI uri;
        try {
            uri = new URI(address);
        } catch (URISyntaxException | IllegalArgumentException ignored) {
            return Collections.singletonList(address);
        }
        if (!"https".equals(uri.getScheme()) || uri.getUserInfo() != null) {
            return Collections.singletonList(address);
        }
        String host = uri.getHost();
        List<String> routes = new ArrayList<>();
        routes.add(address);
        if ("raw.githubusercontent.com".equals(host)) {
            String path = uri.getPath();
            if (path == null) {
                return routes;
            }
            String[] parts = path.replaceAll("^/+|/+$", "").split("/");
            if (parts.length < 4) {
                return routes;
            }
            StringBuilder cdn = new StringBuilder("https://cdn.jsdelivr.net/gh/")
                    .append(parts[0]).append('/').append(parts[1]).append('@').append(parts[2]).append('/');
            for (int i = 3; i < parts.length; i++) {
                if (i > 3) {
                    cdn.append('/');
                }
                cdn.append(parts[i]);
            }
            routes.add(cdn.toString());
        } else if (!"github.com".equals(host) && !"api.github.com".equals(host)) {
            return routes;
        }
        routes.add("https://gh-proxy.org/" + address);
        routes.add("https://ghfast.top/" + address);
        return new ArrayList<>(new LinkedHashSet<>(routes));
    }

    public static boolean releaseAsset(String address) {
        try {
            URI uri = new URI(address);
            String path = uri.getPath();
            return "https".equals(uri.getScheme()) && uri.getUserInfo() == null
                    && "github.com".equals(uri.getHost()) && path != null
                    && path.startsWith("/HuHoBot/PenguinAgent/releases/download/") && !path.contains("..");
        } catch (URISyntaxException | IllegalArgumentException ignored) {
            return false;
        }
    }
}
