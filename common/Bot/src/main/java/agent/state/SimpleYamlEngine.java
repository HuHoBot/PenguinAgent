package agent.state;

import com.alibaba.fastjson.JSON;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Platform-independent reader/writer for the small YAML subset used by plugin state files. */
public final class SimpleYamlEngine {
    private static final Pattern INTEGER = Pattern.compile("-?\\d+");

    private SimpleYamlEngine() {
    }

    public static Map<String, Object> read(File file) {
        if (file.length() > 2L * 1024 * 1024) {
            throw new IllegalArgumentException("YAML 超过 2 MiB");
        }
        try {
            return parse(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    public static Map<String, Object> parse(String text) {
        return new Parser(text.startsWith("\uFEFF") ? text.substring(1) : text).parse();
    }

    public static void write(File file, Map<String, ?> values, List<String> header) {
        StringBuilder result = new StringBuilder();
        for (String line : header) {
            result.append("# ").append(line).append('\n');
        }
        writeMap(result, values, 0);
        try {
            File parent = file.getParentFile();
            if (parent != null) {
                Files.createDirectories(parent.toPath());
            }
            Files.write(file.toPath(), result.toString().getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private static final class Row {
        final int indent;
        final String value;
        final int line;

        Row(int indent, String value, int line) {
            this.indent = indent;
            this.value = value;
            this.line = line;
        }
    }

    private static final class Parser {
        private final List<Row> rows = new ArrayList<>();
        private int cursor;

        Parser(String text) {
            String[] lines = text.split("\\R", -1);
            for (int i = 0; i < lines.length; i++) {
                String content = trimEnd(stripComment(lines[i]));
                if (content.trim().isEmpty() || "---".equals(content.trim()) || "...".equals(content.trim())) {
                    continue;
                }
                int indent = 0;
                while (indent < content.length() && content.charAt(indent) == ' ') {
                    indent++;
                }
                if (indent < content.length() && content.charAt(indent) == '\t') {
                    throw new IllegalArgumentException("第 " + (i + 1) + " 行缩进请用空格");
                }
                rows.add(new Row(indent, content.substring(indent), i + 1));
            }
        }

        Map<String, Object> parse() {
            if (rows.isEmpty()) {
                return new LinkedHashMap<>();
            }
            Object document = readBlock(rows.get(0).indent, 0);
            if (cursor != rows.size() || !(document instanceof Map)) {
                throw new IllegalArgumentException("第 " + (cursor < rows.size() ? rows.get(cursor).line : 1)
                        + " 行的 YAML 结构不受支持");
            }
            @SuppressWarnings("unchecked") Map<String, Object> result = (Map<String, Object>) document;
            return result;
        }

        private Object readBlock(int indent, int depth) {
            if (depth > 32) {
                throw new IllegalArgumentException("YAML 嵌套超过 32 层");
            }
            if (isItem(rows.get(cursor).value)) {
                List<Object> items = new ArrayList<>();
                while (cursor < rows.size() && rows.get(cursor).indent == indent && isItem(rows.get(cursor).value)) {
                    Row row = rows.get(cursor++);
                    String item = row.value.substring(1).trim();
                    if (item.isEmpty()) {
                        Row next = cursor < rows.size() ? rows.get(cursor) : null;
                        items.add(next != null && next.indent > indent ? readBlock(next.indent, depth + 1) : null);
                    } else if (delimiter(item, ':') > 0) {
                        Map<String, Object> map = new LinkedHashMap<>();
                        int keyIndent = indent;
                        while (keyIndent - indent < row.value.length() &&
                                (row.value.charAt(keyIndent - indent) == '-'
                                        || Character.isWhitespace(row.value.charAt(keyIndent - indent)))) {
                            keyIndent++;
                        }
                        entry(new Row(keyIndent, item, row.line), map, depth);
                        while (cursor < rows.size() && rows.get(cursor).indent == keyIndent && !isItem(rows.get(cursor).value)) {
                            entry(rows.get(cursor++), map, depth);
                        }
                        items.add(map);
                    } else {
                        items.add(parseScalar(item));
                    }
                }
                return items;
            }
            Map<String, Object> map = new LinkedHashMap<>();
            while (cursor < rows.size() && rows.get(cursor).indent == indent && !isItem(rows.get(cursor).value)) {
                entry(rows.get(cursor++), map, depth);
            }
            return map;
        }

        private void entry(Row row, Map<String, Object> map, int depth) {
            int colon = delimiter(row.value, ':');
            if (colon <= 0) {
                throw new IllegalArgumentException("第 " + row.line + " 行不是键值项");
            }
            String key = String.valueOf(parseScalar(row.value.substring(0, colon).trim()));
            if (map.containsKey(key)) {
                throw new IllegalArgumentException("第 " + row.line + " 行存在重复键 " + key);
            }
            String rest = row.value.substring(colon + 1).trim();
            Row next = cursor < rows.size() ? rows.get(cursor) : null;
            if (!rest.isEmpty()) {
                map.put(key, parseScalar(rest));
            } else if (next != null && (next.indent > row.indent
                    || (next.indent == row.indent && isItem(next.value)))) {
                map.put(key, readBlock(next.indent, depth + 1));
            } else {
                map.put(key, null);
            }
        }
    }

    private static boolean isItem(String text) {
        return text.equals("-") || text.startsWith("- ");
    }

    private static String trimEnd(String text) {
        int end = text.length();
        while (end > 0 && Character.isWhitespace(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end);
    }

    private static String stripComment(String text) {
        int at = delimiter(text, '#');
        return at < 0 ? text : text.substring(0, at);
    }

    /** Find a delimiter outside quotes, using the same inline/block YAML rules as the writer. */
    private static int delimiter(String text, char wanted) {
        char quote = 0;
        boolean escape = false;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (escape) {
                escape = false;
                continue;
            }
            if (quote != 0) {
                if (quote == '"' && ch == '\\') {
                    escape = true;
                } else if (ch == quote) {
                    quote = 0;
                }
            } else if ((ch == '\'' || ch == '"') && (i == 0 || Character.isWhitespace(text.charAt(i - 1))
                    || "[:,".indexOf(text.charAt(i - 1)) >= 0)) {
                quote = ch;
            } else if (ch == wanted && (wanted == '#' ? i == 0 || Character.isWhitespace(text.charAt(i - 1))
                    : wanted != ':' || i == text.length() - 1 || Character.isWhitespace(text.charAt(i + 1)))) {
                return i;
            }
        }
        return -1;
    }

    private static List<Object> inlineScalars(String text) {
        String rest = text.trim();
        List<Object> result = new ArrayList<>();
        while (!rest.isEmpty()) {
            int comma = delimiter(rest, ',');
            if (comma < 0) {
                result.add(parseScalar(rest));
                break;
            }
            result.add(parseScalar(rest.substring(0, comma).trim()));
            rest = rest.substring(comma + 1).trim();
        }
        return result;
    }

    public static Object parseScalar(String value) {
        if ("true".equals(value)) return true;
        if ("false".equals(value)) return false;
        if ("null".equals(value) || "~".equals(value)) return null;
        if ("{}".equals(value)) return new LinkedHashMap<String, Object>();
        if ("[]".equals(value)) return new ArrayList<>();
        if (INTEGER.matcher(value).matches()) {
            try {
                long number = Long.parseLong(value);
                return number >= Integer.MIN_VALUE && number <= Integer.MAX_VALUE ? (Object) (int) number : number;
            } catch (NumberFormatException ignored) {
                return value;
            }
        }
        if (value.length() >= 2 && value.startsWith("[") && value.endsWith("]")) {
            return inlineScalars(value.substring(1, value.length() - 1));
        }
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            try {
                return (String) JSON.parse(value);
            } catch (RuntimeException ignored) {
                return value.substring(1, value.length() - 1);
            }
        }
        if (value.length() >= 2 && value.startsWith("'") && value.endsWith("'")) {
            return value.substring(1, value.length() - 1).replace("''", "'");
        }
        return value;
    }

    public static String formatScalar(Object value) {
        if (value == null) return "null";
        if (value instanceof Number || value instanceof Boolean) return value.toString();
        if (value instanceof String) {
            String text = (String) value;
            Object parsed = parseScalar(text);
            // Quote any token the parser would turn into another type (null, ~, [], {}, numbers,
            // booleans, inline lists, or already quoted strings). State must survive a write/read cycle.
            if (text.isEmpty() || text.indexOf(':') >= 0 || text.indexOf('#') >= 0
                    || text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0 || text.indexOf('\t') >= 0
                    || text.indexOf('\u2028') >= 0 || text.indexOf('\u2029') >= 0
                    || text.startsWith(" ") || text.endsWith(" ")
                    || !(parsed instanceof String) || !text.equals(parsed)) {
                return JSON.toJSONString(text);
            }
            return text;
        }
        return "\"" + value.toString().replace("\"", "\\\"") + "\"";
    }

    private static void writeMap(StringBuilder out, Map<String, ?> map, int indent) {
        String pad = spaces(indent);
        for (Map.Entry<String, ?> entry : map.entrySet()) {
            String key = entry.getKey();
            Object value = entry.getValue();
            if (value instanceof Map) {
                Map<String, ?> nested = castMap(value);
                if (nested.isEmpty()) {
                    out.append(pad).append(key).append(": {}\n");
                } else {
                    out.append(pad).append(key).append(":\n");
                    writeMap(out, nested, indent + 1);
                }
            } else if (value instanceof List) {
                List<?> list = (List<?>) value;
                if (list.isEmpty()) {
                    out.append(pad).append(key).append(": []\n");
                } else {
                    out.append(pad).append(key).append(":\n");
                    writeList(out, list, indent + 1);
                }
            } else {
                writeEntry(out, pad, key, value);
            }
        }
    }

    /** Write sequence items recursively; the first mapping value may itself be a collection. */
    private static void writeList(StringBuilder out, List<?> values, int indent) {
        String pad = spaces(indent);
        for (Object item : values) {
            if (item instanceof Map) {
                Map<String, ?> map = castMap(item);
                if (map.isEmpty()) {
                    out.append(pad).append("- {}\n");
                    continue;
                }
                Map.Entry<String, ?> first = map.entrySet().iterator().next();
                Object value = first.getValue();
                if (value instanceof Map && !((Map<?, ?>) value).isEmpty()) {
                    out.append(pad).append("- ").append(first.getKey()).append(":\n");
                    writeMap(out, castMap(value), indent + 2);
                } else if (value instanceof List && !((List<?>) value).isEmpty()) {
                    out.append(pad).append("- ").append(first.getKey()).append(":\n");
                    writeList(out, (List<?>) value, indent + 2);
                } else {
                    out.append(pad).append("- ").append(first.getKey()).append(": ")
                            .append(value instanceof Map ? "{}" : value instanceof List ? "[]" : formatScalar(value))
                            .append('\n');
                }
                for (Map.Entry<String, ?> remaining : map.entrySet()) {
                    if (!remaining.getKey().equals(first.getKey())) {
                        writeEntry(out, pad + "  ", remaining.getKey(), remaining.getValue());
                    }
                }
            } else if (item instanceof List && !((List<?>) item).isEmpty()) {
                out.append(pad).append("-\n");
                writeList(out, (List<?>) item, indent + 1);
            } else {
                out.append(pad).append("- ")
                        .append(item instanceof List ? "[]" : formatScalar(item)).append('\n');
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, ?> castMap(Object value) {
        return (Map<String, ?>) value;
    }

    private static String spaces(int levels) {
        StringBuilder out = new StringBuilder(levels * 2);
        for (int i = 0; i < levels; i++) out.append("  ");
        return out.toString();
    }

    private static void writeEntry(StringBuilder out, String pad, String key, Object value) {
        if (value instanceof Map) {
            Map<String, ?> nested = castMap(value);
            if (nested.isEmpty()) {
                out.append(pad).append(key).append(": {}\n");
            } else {
                out.append(pad).append(key).append(":\n");
                writeMap(out, nested, pad.length() / 2 + 1);
            }
        } else if (value instanceof List) {
            List<?> list = (List<?>) value;
            if (list.isEmpty()) {
                out.append(pad).append(key).append(": []\n");
            } else {
                out.append(pad).append(key).append(":\n");
                writeList(out, list, pad.length() / 2 + 1);
            }
        } else {
            out.append(pad).append(key).append(": ").append(formatScalar(value)).append('\n');
        }
    }
}
