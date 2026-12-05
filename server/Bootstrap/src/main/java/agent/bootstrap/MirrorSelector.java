package agent.bootstrap;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.ToLongFunction;

/** Local tier policy is immutable: Worker-supplied mirrors can only be volunteers, never owners. */
public final class MirrorSelector {
    public static final int OWNER = 0, VOLUNTEER = 1, GITHUB_MIRROR = 2, CF_GITHUB = 3, GITHUB = 4;
    private MirrorSelector() { }

    public static final class Mirror {
        public final String id;
        public final int tier;
        public final String url;
        public final String probeUrl;
        public final long latencyMillis;

        public Mirror(String id, int tier, String url, String probeUrl, long latencyMillis) {
            if (tier < OWNER || tier > GITHUB) throw new IllegalArgumentException("未知镜像级别");
            SafeHttp.safeUrl(url);
            SafeHttp.safeUrl(probeUrl);
            this.id = id;
            this.tier = tier;
            this.url = url;
            this.probeUrl = probeUrl;
            this.latencyMillis = latencyMillis;
        }

        public Mirror withLatency(long latency) { return new Mirror(id, tier, url, probeUrl, latency); }
    }

    public static List<Mirror> candidates(SignedManifest manifest, SignedManifest.Asset asset,
                                           List<String> ownerBases, List<String> volunteerBases,
                                           List<String> githubMirrorBases, String cfGithubBase) {
        List<Mirror> mirrors = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        appendCas(mirrors, seen, OWNER, "owned", ownerBases, asset.sha256);
        appendCas(mirrors, seen, VOLUNTEER, "volunteer", volunteerBases, asset.sha256);
        String githubAsset = "https://github.com/HuHoBot/PenguinAgent/releases/download/"
            + manifest.tag + "/" + asset.fileName;
        for (String base : githubMirrorBases) {
            String normalized = SafeHttp.safeBase(base).toString();
            add(mirrors, seen, new Mirror(normalized, GITHUB_MIRROR,
                normalized + githubAsset, normalized, Long.MAX_VALUE));
        }
        if (cfGithubBase != null && !cfGithubBase.isEmpty()) {
            String normalized = SafeHttp.safeBase(cfGithubBase).toString();
            add(mirrors, seen, new Mirror(normalized, CF_GITHUB,
                normalized + githubAsset, normalized, Long.MAX_VALUE));
        }
        add(mirrors, seen, new Mirror("github", GITHUB, githubAsset, githubAsset, Long.MAX_VALUE));
        return mirrors;
    }

    public static List<Mirror> rank(List<Mirror> mirrors, ToLongFunction<Mirror> latency) {
        List<Mirror> measured = new ArrayList<>();
        for (Mirror mirror : mirrors) measured.add(mirror.withLatency(latency.applyAsLong(mirror)));
        measured.sort(Comparator.comparingInt((Mirror mirror) -> mirror.tier)
            .thenComparingLong(mirror -> mirror.latencyMillis)
            .thenComparing(mirror -> mirror.id));
        return measured;
    }

    private static void appendCas(List<Mirror> into, Set<String> seen, int tier, String id,
                                  List<String> bases, String hash) {
        for (String base : bases) {
            String root = SafeHttp.safeBase(base).toString();
            add(into, seen, new Mirror(id + ":" + root, tier,
                root + "v1/blobs/sha256/" + hash, root + "healthz", Long.MAX_VALUE));
        }
    }

    private static void add(List<Mirror> into, Set<String> seen, Mirror mirror) {
        if (seen.add(mirror.url)) into.add(mirror);
    }
}
