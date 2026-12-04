package agent.spigot.scripting.compat;

import java.util.ArrayList;
import java.util.List;

/**
 * 极小的 JavaScript 词法器，只服务于兼容层的语法改写。
 *
 * <p>它不需要理解语义，只要能把字符串、模板字符串、正则和注释正确地跳过去，
 * 让改写器可以安全地在 token 边界上动手。改写器按「原文切片 + 区间替换」工作，
 * 所以这里保留每个 token 在源码里的起止位置。
 */
final class JsLexer {

    enum Type { IDENT, NUMBER, STRING, TEMPLATE, REGEX, PUNCT, EOF }

    static final class Token {
        final Type type;
        final String text;
        final int start;
        final int end;
        final int line;

        Token(Type type, String text, int start, int end, int line) {
            this.type = type;
            this.text = text;
            this.start = start;
            this.end = end;
            this.line = line;
        }

        boolean is(String value) {
            return text.equals(value);
        }

        boolean isIdent(String value) {
            return type == Type.IDENT && text.equals(value);
        }

        @Override
        public String toString() {
            return type + "(" + text + ")@" + line;
        }
    }

    private JsLexer() {
    }

    static List<Token> lex(String source) {
        List<Token> tokens = new ArrayList<>();
        int i = 0;
        int line = 1;
        int length = source.length();
        while (i < length) {
            char c = source.charAt(i);
            if (c == '\n') {
                line++;
                i++;
                continue;
            }
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            if (c == '/' && i + 1 < length) {
                char next = source.charAt(i + 1);
                if (next == '/') {
                    i = skipLineComment(source, i);
                    continue;
                }
                if (next == '*') {
                    int end = source.indexOf("*/", i + 2);
                    end = end < 0 ? length : end + 2;
                    line += countLines(source, i, end);
                    i = end;
                    continue;
                }
            }
            if (c == '\'' || c == '"') {
                int end = skipString(source, i);
                tokens.add(new Token(Type.STRING, source.substring(i, end), i, end, line));
                line += countLines(source, i, end);
                i = end;
                continue;
            }
            if (c == '`') {
                int end = skipTemplate(source, i);
                tokens.add(new Token(Type.TEMPLATE, source.substring(i, end), i, end, line));
                line += countLines(source, i, end);
                i = end;
                continue;
            }
            if (c == '/' && regexAllowed(tokens)) {
                int end = skipRegex(source, i);
                if (end > i) {
                    tokens.add(new Token(Type.REGEX, source.substring(i, end), i, end, line));
                    i = end;
                    continue;
                }
            }
            if (Character.isDigit(c) || (c == '.' && i + 1 < length && Character.isDigit(source.charAt(i + 1)))) {
                int end = skipNumber(source, i);
                tokens.add(new Token(Type.NUMBER, source.substring(i, end), i, end, line));
                i = end;
                continue;
            }
            if (Character.isJavaIdentifierStart(c) || c == '$') {
                int end = i + 1;
                while (end < length && (Character.isJavaIdentifierPart(source.charAt(end)) || source.charAt(end) == '$')) {
                    end++;
                }
                tokens.add(new Token(Type.IDENT, source.substring(i, end), i, end, line));
                i = end;
                continue;
            }
            int punctEnd = i + 1;
            String punct = source.substring(i, punctEnd);
            // 四字符、三字符、双字符运算符优先，保证 `?.`、`...`、`=>` 这类不会被拆开。
            for (String candidate : new String[]{"...", "===", "!==", "**=", "<<=", ">>=", "&&=", "||=", "??=", "?.", "=>", "==", "!=", "<=", ">=", "&&", "||", "??", "++", "--", "+=", "-=", "*=", "/=", "%=", "&=", "|=", "^=", "<<", ">>", "**"}) {
                if (source.startsWith(candidate, i)) {
                    punct = candidate;
                    punctEnd = i + candidate.length();
                    break;
                }
            }
            tokens.add(new Token(Type.PUNCT, punct, i, punctEnd, line));
            i = punctEnd;
        }
        tokens.add(new Token(Type.EOF, "", length, length, line));
        return tokens;
    }

    private static int countLines(String source, int from, int to) {
        int lines = 0;
        for (int i = from; i < to && i < source.length(); i++) {
            if (source.charAt(i) == '\n') lines++;
        }
        return lines;
    }

    private static int skipLineComment(String source, int start) {
        int end = source.indexOf('\n', start);
        return end < 0 ? source.length() : end;
    }

    private static int skipString(String source, int start) {
        char quote = source.charAt(start);
        int i = start + 1;
        while (i < source.length()) {
            char c = source.charAt(i);
            if (c == '\\') {
                i += 2;
                continue;
            }
            if (c == quote) return i + 1;
            if (c == '\n') return i; // 未闭合：停在换行处，交给调用方报错
            i++;
        }
        return source.length();
    }

    /** 模板字符串里 ${...} 可以嵌套任意表达式，包括字符串和另一个模板。 */
    private static int skipTemplate(String source, int start) {
        int i = start + 1;
        while (i < source.length()) {
            char c = source.charAt(i);
            if (c == '\\') {
                i += 2;
                continue;
            }
            if (c == '`') return i + 1;
            if (c == '$' && i + 1 < source.length() && source.charAt(i + 1) == '{') {
                i = skipBraced(source, i + 2);
                continue;
            }
            i++;
        }
        return source.length();
    }

    /** 从 `${` 之后开始，跳过一段以对应 `}` 结束的代码。 */
    private static int skipBraced(String source, int start) {
        int depth = 1;
        int i = start;
        while (i < source.length()) {
            char c = source.charAt(i);
            if (c == '\'' || c == '"') {
                i = skipString(source, i);
                continue;
            }
            if (c == '`') {
                i = skipTemplate(source, i);
                continue;
            }
            if (c == '/' && i + 1 < source.length() && source.charAt(i + 1) == '/') {
                i = skipLineComment(source, i);
                continue;
            }
            if (c == '/' && i + 1 < source.length() && source.charAt(i + 1) == '*') {
                int end = source.indexOf("*/", i + 2);
                i = end < 0 ? source.length() : end + 2;
                continue;
            }
            if (c == '{') depth++;
            if (c == '}') {
                depth--;
                if (depth == 0) return i + 1;
            }
            i++;
        }
        return source.length();
    }

    private static int skipRegex(String source, int start) {
        int i = start + 1;
        boolean inClass = false;
        while (i < source.length()) {
            char c = source.charAt(i);
            if (c == '\\') {
                i += 2;
                continue;
            }
            if (c == '\n') return start; // 不是正则，按除号处理
            if (c == '[') inClass = true;
            else if (c == ']') inClass = false;
            else if (c == '/' && !inClass) {
                i++;
                while (i < source.length() && Character.isLetter(source.charAt(i))) i++;
                return i;
            }
            i++;
        }
        return start;
    }

    private static int skipNumber(String source, int start) {
        int i = start;
        if (source.charAt(i) == '0' && i + 1 < source.length()) {
            char next = Character.toLowerCase(source.charAt(i + 1));
            if (next == 'x' || next == 'b' || next == 'o') {
                i += 2;
                while (i < source.length() && (Character.isLetterOrDigit(source.charAt(i)) || source.charAt(i) == '_')) i++;
                return i;
            }
        }
        while (i < source.length() && (Character.isDigit(source.charAt(i)) || source.charAt(i) == '_')) i++;
        if (i < source.length() && source.charAt(i) == '.') {
            i++;
            while (i < source.length() && Character.isDigit(source.charAt(i))) i++;
        }
        if (i < source.length() && (source.charAt(i) == 'e' || source.charAt(i) == 'E')) {
            int save = i;
            i++;
            if (i < source.length() && (source.charAt(i) == '+' || source.charAt(i) == '-')) i++;
            if (i < source.length() && Character.isDigit(source.charAt(i))) {
                while (i < source.length() && Character.isDigit(source.charAt(i))) i++;
            } else {
                i = save;
            }
        }
        if (i < source.length() && source.charAt(i) == 'n') i++;
        return i;
    }

    /** 判断 `/` 是正则还是除号：只有出现在表达式起始位置时才是正则。 */
    private static boolean regexAllowed(List<Token> tokens) {
        for (int i = tokens.size() - 1; i >= 0; i--) {
            Token token = tokens.get(i);
            if (token.type == Type.IDENT) {
                return token.text.equals("return") || token.text.equals("typeof") || token.text.equals("case")
                        || token.text.equals("in") || token.text.equals("of") || token.text.equals("new")
                        || token.text.equals("delete") || token.text.equals("void") || token.text.equals("instanceof")
                        || token.text.equals("yield") || token.text.equals("await") || token.text.equals("else")
                        || token.text.equals("do");
            }
            if (token.type == Type.NUMBER || token.type == Type.STRING || token.type == Type.TEMPLATE
                    || token.type == Type.REGEX) {
                return false;
            }
            if (token.type == Type.PUNCT) {
                return !(token.text.equals(")") || token.text.equals("]") || token.text.equals("}"));
            }
            return true;
        }
        return true;
    }
}
