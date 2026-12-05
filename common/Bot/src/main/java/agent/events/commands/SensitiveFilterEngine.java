package agent.events.commands;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import kotlin.Pair;

/** Local moderation and optional, fail-open AI second review; called through the Kotlin ABI facade. */
public final class SensitiveFilterEngine {
    private static final List<String> DEFAULT_WORDS = Arrays.asList("傻逼", "操你", "色情", "反动", "赌博");
    private static final int MAX_REVIEW_CHARS = 2048;
    private static final int CONNECT_TIMEOUT_MS = 2500;
    private static final int READ_TIMEOUT_MS = 4000;
    private static final String BLOCKED_TEXT = "【内容已拦截】";
    private static final String REVIEW_PROMPT = "只做内容安全二审。必须只输出JSON：{\"violation\":true或false,\"reason\":\"简短原因\"}。不要复述原文。";

    private SensitiveFilterEngine() {
    }

    public static List<String> builtInWords() {
        return new ArrayList<>(DEFAULT_WORDS);
    }

    public static List<String> effectiveWords(List<String> words, boolean allowNone) {
        LinkedHashSet<String> selected = new LinkedHashSet<>();
        if (!allowNone) {
            selected.addAll(DEFAULT_WORDS);
        }
        for (String word : words) {
            String trimmed = trimWhitespace(word);
            if (trimmed.length() >= 2) {
                selected.add(trimmed);
            }
        }
        return new ArrayList<>(selected);
    }

    public static SensitiveAuditResult inspect(String value, List<String> words, boolean allowNone,
                                               String baseUrl, String apiKey, String model, boolean aiReview) {
        if (isBlank(value)) {
            return new SensitiveAuditResult(value, value, Collections.emptyList(), false, false, "");
        }
        List<String> matches = findMatches(value, words, allowNone);
        boolean locallyBlocked = !matches.isEmpty();
        AiVerdict ai = !locallyBlocked && aiReview && !isBlank(baseUrl) && !isBlank(apiKey)
            ? reviewWithAi(value, baseUrl, apiKey, model) : AiVerdict.ALLOW;
        String sanitized = locallyBlocked ? maskLiteralMatches(value, matches) : ai.blocked ? BLOCKED_TEXT : value;
        return new SensitiveAuditResult(value, sanitized, matches, locallyBlocked || ai.blocked, ai.blocked, ai.reason);
    }

    public static List<String> findMatches(String value, List<String> words, boolean allowNone) {
        if (isBlank(value)) {
            return Collections.emptyList();
        }
        String haystack = canonical(value);
        List<String> matches = new ArrayList<>();
        for (String word : effectiveWords(words, allowNone)) {
            String needle = canonical(word);
            if (needle.length() >= 2 && haystack.contains(needle)) {
                matches.add(word);
            }
        }
        return matches;
    }

    public static String maskWrapped(String value, List<String> matches) {
        String result = value;
        for (String word : longestFirst(matches)) {
            if (!isBlank(word)) {
                result = replaceIgnoringCase(result, word, "*" + word + "*");
            }
        }
        return result;
    }

    public static Pair<String, List<String>> maskForAi(String value, List<String> words, boolean allowNone) {
        List<String> hits = findMatches(value, words, allowNone);
        if (hits.isEmpty()) {
            return new Pair<>(value, Collections.emptyList());
        }
        return new Pair<>(maskWrapped(value, hits), hits);
    }

    public static String filter(String value, String baseUrl, String apiKey, String model,
                                List<String> words, boolean allowNone, boolean aiReview) {
        return inspect(value, words, allowNone, baseUrl, apiKey, model, aiReview).getSanitized();
    }

    private static AiVerdict reviewWithAi(String value, String baseUrl, String apiKey, String model) {
        if (value.length() > MAX_REVIEW_CHARS) {
            return AiVerdict.ALLOW;
        }
        HttpURLConnection connection = null;
        try {
            int urlEnd = baseUrl.length();
            while (urlEnd > 0 && baseUrl.charAt(urlEnd - 1) == '/') {
                urlEnd--;
            }
            connection = (HttpURLConnection) new URL(baseUrl.substring(0, urlEnd) + "/chat/completions").openConnection();
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("Authorization", "Bearer " + apiKey);
            JSONObject body = new JSONObject();
            body.put("model", isBlank(model) ? "gpt-4o-mini" : model);
            body.put("temperature", 0.0);
            body.put("max_tokens", 80);
            JSONArray messages = new JSONArray();
            JSONObject system = new JSONObject();
            system.put("role", "system");
            system.put("content", REVIEW_PROMPT);
            messages.add(system);
            JSONObject user = new JSONObject();
            user.put("role", "user");
            user.put("content", value);
            messages.add(user);
            body.put("messages", messages);
            try (OutputStream output = connection.getOutputStream()) {
                output.write(body.toJSONString().getBytes(StandardCharsets.UTF_8));
            }
            int status = connection.getResponseCode();
            if (status < 200 || status > 299) {
                return AiVerdict.ALLOW;
            }
            String response;
            try (InputStream input = connection.getInputStream()) {
                response = readUtf8(input);
            }
            JSONObject payload = JSON.parseObject(response);
            if (payload == null) {
                return AiVerdict.ALLOW;
            }
            JSONArray choices = payload.getJSONArray("choices");
            JSONObject choice = choices == null || choices.isEmpty() ? null : choices.getJSONObject(0);
            JSONObject message = choice == null ? null : choice.getJSONObject("message");
            String content = message == null ? null : message.getString("content");
            if (content == null) {
                return AiVerdict.ALLOW;
            }
            // Retain compatibility with responses that wrap a JSON object in brief prose/code fences.
            int start = content.indexOf('{');
            int end = content.lastIndexOf('}');
            if (start < 0 || end <= start) {
                return AiVerdict.ALLOW;
            }
            JSONObject verdict = JSON.parseObject(content.substring(start, end + 1));
            // Fastjson's getBooleanValue also coerces strings and numbers; only a JSON boolean true is approval.
            if (verdict == null || !Boolean.TRUE.equals(verdict.get("violation"))) {
                return AiVerdict.ALLOW;
            }
            String reason = verdict.getString("reason");
            return new AiVerdict(true, reason == null ? "" : reason.substring(0, Math.min(reason.length(), 120)));
        } catch (Exception ignored) {
            return AiVerdict.ALLOW;
        } finally {
            if (connection != null) {
                try {
                    connection.disconnect();
                } catch (Exception ignored) {
                    // A failed cleanup must not turn an unavailable AI review into a blocked message.
                }
            }
        }
    }

    private static String readUtf8(InputStream input) throws java.io.IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        for (int count; (count = input.read(buffer)) != -1; ) {
            bytes.write(buffer, 0, count);
        }
        return new String(bytes.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String canonical(String value) {
        String lower = Normalizer.normalize(value, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        StringBuilder canonical = new StringBuilder(lower.length());
        for (int index = 0; index < lower.length(); index++) {
            char character = lower.charAt(index);
            int type = Character.getType(character);
            if (isWhitespace(character) || character == '\u200B' || character == '\u200C' ||
                character == '\u200D' || character == '\uFEFF' ||
                type == Character.CONNECTOR_PUNCTUATION || type == Character.DASH_PUNCTUATION ||
                type == Character.START_PUNCTUATION || type == Character.END_PUNCTUATION ||
                type == Character.INITIAL_QUOTE_PUNCTUATION || type == Character.FINAL_QUOTE_PUNCTUATION ||
                type == Character.OTHER_PUNCTUATION) {
                continue;
            }
            canonical.append(character);
        }
        return canonical.toString();
    }

    private static String maskLiteralMatches(String value, List<String> matches) {
        String result = value;
        for (String word : longestFirst(matches)) {
            if (!isBlank(word)) {
                char[] stars = new char[word.length()];
                Arrays.fill(stars, '*');
                result = replaceIgnoringCase(result, word, new String(stars));
            }
        }
        // If normalization found a separator bypass without a literal hit, do not forward it.
        return result.equals(value) && !matches.isEmpty() ? BLOCKED_TEXT : result;
    }

    private static List<String> longestFirst(List<String> matches) {
        List<String> sorted = new ArrayList<>(matches);
        sorted.sort((left, right) -> Integer.compare(right.length(), left.length()));
        return sorted;
    }

    /** Matches Kotlin's case-insensitive String.replace semantics without regex replacement rules. */
    private static String replaceIgnoringCase(String value, String word, String replacement) {
        StringBuilder output = new StringBuilder(value.length());
        int current = 0;
        for (int index = 0; index <= value.length() - word.length(); ) {
            if (value.regionMatches(true, index, word, 0, word.length())) {
                output.append(value, current, index).append(replacement);
                current = index + word.length();
                index = current;
            } else {
                index++;
            }
        }
        return output.append(value, current, value.length()).toString();
    }

    private static String trimWhitespace(String value) {
        int first = 0;
        int last = value.length();
        while (first < last && isWhitespace(value.charAt(first))) {
            first++;
        }
        while (last > first && isWhitespace(value.charAt(last - 1))) {
            last--;
        }
        return value.substring(first, last);
    }

    private static boolean isWhitespace(char character) {
        return Character.isWhitespace(character) || Character.isSpaceChar(character);
    }

    private static boolean isBlank(String value) {
        if (value == null) {
            return true;
        }
        for (int index = 0; index < value.length(); index++) {
            if (!isWhitespace(value.charAt(index))) {
                return false;
            }
        }
        return true;
    }

    private static final class AiVerdict {
        private static final AiVerdict ALLOW = new AiVerdict(false, "");
        private final boolean blocked;
        private final String reason;

        private AiVerdict(boolean blocked, String reason) {
            this.blocked = blocked;
            this.reason = reason;
        }
    }
}
