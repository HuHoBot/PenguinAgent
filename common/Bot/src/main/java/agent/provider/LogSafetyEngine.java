package agent.provider;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Best-effort redaction of credentials in SDK diagnostics. */
public final class LogSafetyEngine {
    private static final Pattern VALUE = Pattern.compile(
        "(?i)([\"']?(?:access[_-]?token|refresh[_-]?token|authorization|api[_-]?key|app[_-]?secret|secret|password)[\"']?\\s*[:=]\\s*[\"']?)([^\"'\\s,}&]+)"
    );
    private static final Pattern BEARER = Pattern.compile("(?i)(Bearer\\s+)[A-Za-z0-9._~+/-]+");

    private LogSafetyEngine() {
    }

    public static String clean(String text) {
        return redact(VALUE, redact(BEARER, text));
    }

    private static String redact(Pattern pattern, String text) {
        Matcher matcher = pattern.matcher(text);
        StringBuffer result = new StringBuffer();
        while (matcher.find()) {
            matcher.appendReplacement(result, Matcher.quoteReplacement(matcher.group(1) + "[REDACTED]"));
        }
        matcher.appendTail(result);
        return result.toString();
    }
}
