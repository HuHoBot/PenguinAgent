package agent.spigot.scripting.compat;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 把新版本 JavaScript 降级到内置 Rhino 1.9.1 能执行的形式。
 *
 * <p>实测 Rhino 1.9.1（ES6 模式）已经支持箭头函数、模板字符串、let/const、
 * 解构、展开、可选链、空值合并、for-of、生成器、Promise 与 BigInt，
 * 真正缺的只有两块：<b>class</b> 和 <b>async/await</b>。所以这里只做这两件事：
 *
 * <ul>
 *   <li>class → 构造函数 + 原型赋值（含 extends / super / getter / setter / 静态成员）</li>
 *   <li>async 函数 → 生成器 + 一个很小的 Promise 驱动（{@code __awaitRun}）</li>
 * </ul>
 *
 * <p>改写按 token 区间替换进行，未触及的源码原样保留（注释、缩进、换行都不动）。
 */
public final class JsDownlevel {

    /** Rhino 缺失且无法在这里安全改写的语法，命中即报错并给出可操作的建议。 */
    private static final String[][] UNSUPPORTED = {
            {"import ", "扩展脚本不支持 import/export，请改用 Bird 提供的接口"},
            {"export ", "扩展脚本不支持 import/export，请改用 Bird 提供的接口"},
            {"for await", "Rhino 不支持 for await，请改用 Promise 链或逐个 await"},
    };

    private JsDownlevel() {
    }

    public static TranspileResult downlevel(String source) {
        TranspileResult result = new TranspileResult(source, "javascript");
        String code = source;
        int classes = 0;
        int asyncs = 0;
        for (int round = 0; round < 200; round++) {
            List<JsLexer.Token> tokens = JsLexer.lex(code);
            JsLexer.Token classToken = null;
            JsLexer.Token asyncToken = null;
            for (JsLexer.Token token : tokens) {
                if (token.type == JsLexer.Type.IDENT && token.is("class") && classToken == null) classToken = token;
                if (token.type == JsLexer.Type.IDENT && token.is("async") && asyncToken == null) asyncToken = token;
            }
            if (classToken == null && asyncToken == null) break;
            if (classToken != null) {
                Edit edit = rewriteClass(code, tokens, classToken, result);
                if (!edit.replacement.isEmpty()) classes++;
                code = edit.apply(code);
            } else {
                Edit edit = rewriteAsync(code, tokens, asyncToken, result);
                if (!edit.replacement.isEmpty()) asyncs++;
                code = edit.apply(code);
            }
        }
        if (code.contains("class ") || code.contains("async ")) {
            result.warn("仍有 class/async 语法未能改写，可能是写法超出兼容层支持范围");
        }
        for (String[] rule : UNSUPPORTED) {
            if (code.contains(rule[0])) result.warn(rule[1]);
        }
        if (classes > 0 || asyncs > 0) {
            StringBuilder note = new StringBuilder("已降级到 Rhino：");
            if (classes > 0) note.append(classes).append(" 个 class");
            if (classes > 0 && asyncs > 0) note.append("、");
            if (asyncs > 0) note.append(asyncs).append(" 个 async 函数");
            result.note(note.toString());
            result.changed = true;
        }
        result.code = code;
        return result;
    }

    /** 一段待替换的区间。 */
    private static final class Edit {
        final int start;
        final int end;
        final String replacement;

        Edit(int start, int end, String replacement) {
            this.start = start;
            this.end = end;
            this.replacement = replacement;
        }

        String apply(String source) {
            return source.substring(0, start) + replacement + source.substring(end);
        }
    }

    // ───────────────────────────── async / await ─────────────────────────────

    private static Edit rewriteAsync(String source, List<JsLexer.Token> tokens, JsLexer.Token async, TranspileResult result) {
        int index = tokens.indexOf(async);
        JsLexer.Token next = tokens.get(index + 1);

        if (next.is("function")) {
            int cursor = index + 2;
            String name = "";
            if (tokens.get(cursor).type == JsLexer.Type.IDENT && !tokens.get(cursor).is("(")) {
                name = tokens.get(cursor).text;
                cursor++;
            }
            int paramsStart = cursor;
            if (!tokens.get(paramsStart).is("(")) {
                result.warn("无法解析 async function 的参数列表（第 " + async.line + " 行），已跳过");
                return new Edit(async.start, async.end, "");
            }
            int paramsEnd = matchParen(tokens, paramsStart);
            int bodyStart = paramsEnd + 1;
            if (!tokens.get(bodyStart).is("{")) {
                result.warn("无法解析 async function 的函数体（第 " + async.line + " 行），已跳过");
                return new Edit(async.start, async.end, "");
            }
            int bodyEnd = matchBrace(tokens, bodyStart);
            String params = slice(source, tokens, paramsStart, paramsEnd + 1);
            String awaited = replaceAwait(source, tokens, bodyStart + 1, bodyEnd, result);
            String head = name.isEmpty() ? "function" : "function " + name;
            String replacement = head + params + " { return __awaitRun((function* () {" + awaited + "})()); }";
            return new Edit(async.start, tokens.get(bodyEnd).end, replacement);
        }

        // 箭头函数：async (a, b) => ... / async a => ...
        boolean arrow = next.is("(") || (next.type == JsLexer.Type.IDENT && !next.is("function"));
        if (!arrow) {
            result.warn("无法识别的 async 用法（第 " + async.line + " 行），已跳过");
            return new Edit(async.start, async.end, "");
        }
        int paramsStart = index + 1;
        int paramsEnd;
        String params;
        if (next.is("(")) {
            paramsEnd = matchParen(tokens, paramsStart);
            params = slice(source, tokens, paramsStart, paramsEnd + 1);
        } else {
            paramsEnd = paramsStart;
            params = next.text;
        }
        int arrowIndex = paramsEnd + 1;
        if (!tokens.get(arrowIndex).is("=>")) {
            // 可能是对象字面量里的 async 方法：async foo(a) { ... }
            if (next.type == JsLexer.Type.IDENT && tokens.get(arrowIndex).is("(")) {
                int methodParamsEnd = matchParen(tokens, arrowIndex);
                int methodBodyStart = methodParamsEnd + 1;
                if (tokens.get(methodBodyStart).is("{")) {
                    int methodBodyEnd = matchBrace(tokens, methodBodyStart);
                    String methodParams = slice(source, tokens, arrowIndex, methodParamsEnd + 1);
                    String awaited = replaceAwait(source, tokens, methodBodyStart + 1, methodBodyEnd, result);
                    String replacement = next.text + ": function" + methodParams
                            + " { return __awaitRun((function* () {" + awaited + "})()); }";
                    return new Edit(async.start, tokens.get(methodBodyEnd).end, replacement);
                }
            }
            result.warn("async 后面不是箭头函数或方法（第 " + async.line + " 行），已跳过");
            return new Edit(async.start, async.end, "");
        }
        int bodyStart = arrowIndex + 1;
        if (tokens.get(bodyStart).is("{")) {
            int bodyEnd = matchBrace(tokens, bodyStart);
            String awaited = replaceAwait(source, tokens, bodyStart + 1, bodyEnd, result);
            String replacement = params + " => __awaitRun((function* () {" + awaited + "})())";
            return new Edit(async.start, tokens.get(bodyEnd).end, replacement);
        }
        // 表达式体：一直取到同级的分号 / 逗号 / 右括号 / 换行为止
        int expressionEnd = expressionEnd(tokens, bodyStart);
        String expression = slice(source, tokens, bodyStart, expressionEnd);
        String awaited = replaceAwaitInExpression(source, tokens, bodyStart, expressionEnd, result);
        String replacement = params + " => __awaitRun((function* () { return (" + awaited + "); })())";
        return new Edit(async.start, tokens.get(expressionEnd - 1).end, replacement);
    }

    /** 在 [from, to) 的函数体里把 await 换成 yield，嵌套函数的函数体整体跳过。 */
    private static String replaceAwait(String source, List<JsLexer.Token> tokens, int from, int to, TranspileResult result) {
        StringBuilder out = new StringBuilder();
        int cursor = tokens.get(from).start;
        for (int i = from; i < to; i++) {
            JsLexer.Token token = tokens.get(i);
            if (token.type == JsLexer.Type.IDENT && token.is("function")) {
                int bodyStart = findFunctionBody(tokens, i, to);
                if (bodyStart > 0) {
                    int bodyEnd = matchBrace(tokens, bodyStart);
                    // 嵌套函数的 await 属于它自己（若是 async 会在后续轮次处理）
                    i = bodyEnd;
                    continue;
                }
            }
            if (token.type == JsLexer.Type.IDENT && token.is("await")) {
                out.append(source, cursor, token.start).append("yield");
                cursor = token.end;
            }
        }
        out.append(source, cursor, tokens.get(to).start);
        return out.toString();
    }

    private static String replaceAwaitInExpression(String source, List<JsLexer.Token> tokens, int from, int to, TranspileResult result) {
        StringBuilder out = new StringBuilder();
        int cursor = tokens.get(from).start;
        for (int i = from; i < to; i++) {
            JsLexer.Token token = tokens.get(i);
            if (token.type == JsLexer.Type.IDENT && token.is("await")) {
                out.append(source, cursor, token.start).append("yield");
                cursor = token.end;
            }
        }
        out.append(source, cursor, tokens.get(to - 1).end);
        return out.toString();
    }

    private static int findFunctionBody(List<JsLexer.Token> tokens, int functionIndex, int limit) {
        for (int i = functionIndex + 1; i < limit; i++) {
            JsLexer.Token token = tokens.get(i);
            if (token.is("(")) {
                int close = matchParen(tokens, i);
                if (close + 1 < limit && tokens.get(close + 1).is("{")) return close + 1;
                return -1;
            }
            if (token.is("=>")) return -1;
        }
        return -1;
    }

    /** 表达式体的结束位置（不含）：分号、逗号、右括号或换行。 */
    private static int expressionEnd(List<JsLexer.Token> tokens, int from) {
        int depth = 0;
        for (int i = from; i < tokens.size(); i++) {
            JsLexer.Token token = tokens.get(i);
            if (token.type == JsLexer.Type.EOF) return i;
            if (token.is("(") || token.is("[") || token.is("{")) depth++;
            else if (token.is(")") || token.is("]") || token.is("}")) {
                if (depth == 0) return i;
                depth--;
            } else if (depth == 0 && (token.is(";") || token.is(","))) {
                return i;
            }
        }
        return tokens.size() - 1;
    }

    // ───────────────────────────── class ─────────────────────────────

    private static Edit rewriteClass(String source, List<JsLexer.Token> tokens, JsLexer.Token classToken, TranspileResult result) {
        int index = tokens.indexOf(classToken);
        int cursor = index + 1;
        String name = "";
        if (tokens.get(cursor).type == JsLexer.Type.IDENT && !tokens.get(cursor).is("extends")) {
            name = tokens.get(cursor).text;
            cursor++;
        }
        String base = "";
        if (tokens.get(cursor).is("extends")) {
            int baseStart = cursor + 1;
            int baseEnd = baseStart;
            while (baseEnd < tokens.size() && !tokens.get(baseEnd).is("{")) baseEnd++;
            base = slice(source, tokens, baseStart, baseEnd).trim();
            cursor = baseEnd;
        }
        if (!tokens.get(cursor).is("{")) {
            result.warn("无法解析 class 定义（第 " + classToken.line + " 行），已跳过");
            return new Edit(classToken.start, classToken.end, "");
        }
        int bodyStart = cursor;
        int bodyEnd = matchBrace(tokens, bodyStart);
        boolean anonymous = name.isEmpty();
        String jsName = anonymous ? "__Class" + classToken.line : name;

        List<Member> members = parseMembers(source, tokens, bodyStart + 1, bodyEnd, result);
        if (members == null) {
            result.warn("class " + jsName + " 的成员超出兼容层支持范围，已跳过");
            return new Edit(classToken.start, tokens.get(bodyEnd).end, source.substring(classToken.start, tokens.get(bodyEnd).end));
        }

        Member constructor = null;
        for (Member member : members) {
            if (member.isConstructor) {
                constructor = member;
                break;
            }
        }

        StringBuilder out = new StringBuilder();
        if (anonymous) out.append("(function () {\n");
        if (!base.isEmpty() && !anonymous) {
            // 让 extends 的表达式只求值一次，并保留静态继承
            out.append("var __super").append(classToken.line).append(" = ").append(base).append(";\n");
        }
        String superRef = base.isEmpty() ? null : (anonymous ? base : "__super" + classToken.line);

        out.append("function ").append(jsName).append("(");
        out.append(constructor == null ? "" : constructor.params).append(") {\n");
        if (constructor == null) {
            if (superRef != null) out.append("  ").append(superRef).append(".apply(this, arguments);\n");
        } else {
            String body = rewriteSuper(constructor.body, superRef, true);
            out.append(body).append("\n");
        }
        // 类字段在构造函数开头初始化
        for (Member member : members) {
            if (member.field && !member.isStatic && !member.isConstructor) {
                out.append("  this.").append(member.key).append(" = ")
                        .append(member.initializer == null ? "undefined" : member.initializer).append(";\n");
            }
        }
        out.append("}\n");

        if (superRef != null) {
            out.append(jsName).append(".prototype = Object.create(").append(superRef).append(".prototype);\n");
            out.append(jsName).append(".prototype.constructor = ").append(jsName).append(";\n");
            out.append("Object.setPrototypeOf(").append(jsName).append(", ").append(superRef).append(");\n");
        }

        // getter/setter 合并成一次 defineProperty
        java.util.LinkedHashMap<String, Member> getters = new java.util.LinkedHashMap<>();
        java.util.LinkedHashMap<String, Member> setters = new java.util.LinkedHashMap<>();
        for (Member member : members) {
            if (member.isConstructor || member.field) continue;
            if (member.kind == Member.Kind.GET) getters.put(member.key, member);
            else if (member.kind == Member.Kind.SET) setters.put(member.key, member);
        }
        List<String> accessorKeys = new ArrayList<>(getters.keySet());
        for (String key : setters.keySet()) if (!accessorKeys.contains(key)) accessorKeys.add(key);
        for (String key : accessorKeys) {
            out.append("Object.defineProperty(").append(jsName).append(".prototype, ")
                    .append(quote(key)).append(", { configurable: true");
            Member getter = getters.get(key);
            Member setter = setters.get(key);
            if (getter != null) {
                out.append(", get: function () {").append(rewriteSuper(getter.body, superRef, false)).append("}");
            }
            if (setter != null) {
                out.append(", set: function (").append(setter.params).append(") {")
                        .append(rewriteSuper(setter.body, superRef, false)).append("}");
            }
            out.append(" });\n");
        }

        for (Member member : members) {
            if (member.isConstructor || member.field) continue;
            if (member.kind == Member.Kind.GET || member.kind == Member.Kind.SET) continue;
            String target = member.isStatic ? jsName : jsName + ".prototype";
            out.append(target).append(".").append(member.key).append(" = function (")
                    .append(member.params).append(") {")
                    .append(rewriteSuper(member.body, superRef, false)).append("};\n");
        }
        for (Member member : members) {
            if (member.field && member.isStatic) {
                out.append(jsName).append(".").append(member.key).append(" = ")
                        .append(member.initializer == null ? "undefined" : member.initializer).append(";\n");
            }
        }
        if (anonymous) out.append("return ").append(jsName).append(";\n})()");
        return new Edit(classToken.start, tokens.get(bodyEnd).end, out.toString());
    }

    /** class 内部的 super(...) / super.x 改写。 */
    private static String rewriteSuper(String body, String superRef, boolean constructor) {
        if (superRef == null) return body;
        String result = body;
        if (constructor) {
            result = result.replaceAll("\\bsuper\\s*\\(\\s*\\)", java.util.regex.Matcher.quoteReplacement(superRef + ".call(this)"));
            result = result.replaceAll("\\bsuper\\s*\\(", java.util.regex.Matcher.quoteReplacement(superRef + ".call(this, "));
        }
        result = result.replaceAll("\\bsuper\\s*\\.\\s*([A-Za-z_$][A-Za-z0-9_$]*)\\s*\\(\\s*\\)",
                java.util.regex.Matcher.quoteReplacement(superRef + ".prototype.") + "$1.call(this)");
        result = result.replaceAll("\\bsuper\\s*\\.\\s*([A-Za-z_$][A-Za-z0-9_$]*)\\s*\\(",
                java.util.regex.Matcher.quoteReplacement(superRef + ".prototype.") + "$1.call(this, ");
        result = result.replaceAll("\\bsuper\\s*\\.\\s*", java.util.regex.Matcher.quoteReplacement(superRef + ".prototype."));
        return result;
    }

    private static String quote(String key) {
        return "\"" + key.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private static final class Member {
        enum Kind { METHOD, GET, SET }

        Kind kind = Kind.METHOD;
        boolean isStatic;
        boolean field;
        boolean isConstructor;
        String key;
        String params = "";
        String body = "";
        String initializer;

        @Override
        public String toString() {
            return (isStatic ? "static " : "") + key + " (" + kind + ")";
        }
    }

    private static List<Member> parseMembers(String source, List<JsLexer.Token> tokens, int from, int to, TranspileResult result) {
        List<Member> members = new ArrayList<>();
        int i = from;
        while (i < to) {
            JsLexer.Token token = tokens.get(i);
            if (token.is(";")) {
                i++;
                continue;
            }
            Member member = new Member();
            if (token.is("static")) {
                member.isStatic = true;
                i++;
                token = tokens.get(i);
            }
            if (token.is("async")) {
                i++;
                token = tokens.get(i);
            }
            if (token.is("get") || token.is("set")) {
                member.kind = token.is("get") ? Member.Kind.GET : Member.Kind.SET;
                i++;
                token = tokens.get(i);
            }
            if (token.is("*")) {
                i++;
                token = tokens.get(i);
            }
            if (token.is("[")) {
                result.warn("class 计算属性名不在兼容层支持范围内，已跳过该类");
                return null;
            }
            if (token.type != JsLexer.Type.IDENT && token.type != JsLexer.Type.STRING && token.type != JsLexer.Type.NUMBER) {
                result.warn("无法解析 class 成员（第 " + token.line + " 行：" + token.text + "）");
                return null;
            }
            member.key = token.type == JsLexer.Type.STRING ? token.text.substring(1, token.text.length() - 1) : token.text;
            if (member.key.startsWith("#")) {
                result.warn("class 私有字段 " + member.key + " 不在兼容层支持范围内");
                return null;
            }
            member.isConstructor = !member.isStatic && member.key.equals("constructor");
            i++;
            if (i < to && tokens.get(i).is("(")) {
                int paramsEnd = matchParen(tokens, i);
                member.params = slice(source, tokens, i, paramsEnd + 1);
                member.params = member.params.substring(1, member.params.length() - 1);
                int bodyStart = paramsEnd + 1;
                if (bodyStart >= to || !tokens.get(bodyStart).is("{")) {
                    result.warn("class 方法 " + member.key + " 缺少函数体");
                    return null;
                }
                int bodyEnd = matchBrace(tokens, bodyStart);
                member.body = slice(source, tokens, bodyStart + 1, bodyEnd);
                i = bodyEnd + 1;
            } else if (i < to && (tokens.get(i).is("=") || tokens.get(i).is(";"))) {
                member.field = true;
                if (tokens.get(i).is("=")) {
                    int valueStart = i + 1;
                    int valueEnd = valueStart;
                    int depth = 0;
                    while (valueEnd < to) {
                        JsLexer.Token candidate = tokens.get(valueEnd);
                        if (candidate.is("(") || candidate.is("[") || candidate.is("{")) depth++;
                        else if (candidate.is(")") || candidate.is("]") || candidate.is("}")) depth--;
                        else if (depth == 0 && candidate.is(";")) break;
                        valueEnd++;
                    }
                    member.initializer = slice(source, tokens, valueStart, valueEnd).trim();
                    i = valueEnd + 1;
                } else {
                    i++;
                }
            } else {
                result.warn("无法解析 class 成员 " + member.key + " 的写法");
                return null;
            }
            members.add(member);
        }
        return members;
    }

    // ───────────────────────────── 工具 ─────────────────────────────

    private static String slice(String source, List<JsLexer.Token> tokens, int from, int to) {
        if (from >= to) return "";
        int start = tokens.get(from).start;
        int end = tokens.get(to - 1).end;
        return source.substring(start, end);
    }

    private static int matchParen(List<JsLexer.Token> tokens, int openIndex) {
        return match(tokens, openIndex, "(", ")");
    }

    private static int matchBrace(List<JsLexer.Token> tokens, int openIndex) {
        return match(tokens, openIndex, "{", "}");
    }

    private static int match(List<JsLexer.Token> tokens, int openIndex, String open, String close) {
        int depth = 0;
        for (int i = openIndex; i < tokens.size(); i++) {
            JsLexer.Token token = tokens.get(i);
            if (token.type == JsLexer.Type.EOF) return tokens.size() - 1;
            if (token.is(open)) depth++;
            else if (token.is(close)) {
                depth--;
                if (depth == 0) return i;
            }
        }
        return tokens.size() - 1;
    }

    /** 供测试和日志用：判断源码里是否还有 Rhino 不支持的写法。 */
    public static List<String> unsupportedFeatures(String source) {
        List<String> found = new ArrayList<>();
        for (String[] rule : UNSUPPORTED) {
            if (source.contains(rule[0])) found.add(rule[0].trim());
        }
        if (source.toLowerCase(Locale.ROOT).contains("for await")) found.add("for await");
        return found;
    }
}
