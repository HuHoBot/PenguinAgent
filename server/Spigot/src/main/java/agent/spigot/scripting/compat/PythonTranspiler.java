package agent.spigot.scripting.compat;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 把 Python 3 扩展（1.23 及更早版本的 {@code main.py}）转译成内置 Rhino 能跑的 JavaScript。
 *
 * <p>主包从 1.24 起不再内置 Python 引擎，旧扩展因此直接失效。这里做的是<b>源码级转译</b>：
 * 把 Python 的缩进块、表达式与常用内置函数翻成等价的 JS，再配一份
 * {@link PyRuntime#PYTHON_RUNTIME} 语义垫片，让 {@code len / range / str} 这类调用、
 * 字符串/列表/字典方法、切片与 f-string 保持 Python 行为。
 *
 * <p>支持范围（刻意划清，超出即报错而不是猜）：
 * <ul>
 *   <li>语句：def / class / if-elif-else / for / while / try-except-finally / return /
 *       break / continue / pass / raise / assert / global / del / yield / 赋值与元组解包</li>
 *   <li>表达式：算术（含 {@code //}、{@code **}）、比较链、and/or/not、in/is、
 *       条件表达式、lambda、列表/元组/字典/集合、推导式、切片、f-string、{@code %} 格式化</li>
 *   <li>Java 互操作：{@code Bird.xxx()}、{@code player.getName()} 这类属性调用原样保留</li>
 * </ul>
 *
 * <p>不支持：import（没有标准库）、with、装饰器、多继承、星号解包、异步语法。
 * 命中时给出行号，由调用方决定是否继续。
 */
public final class PythonTranspiler {

    private PythonTranspiler() {
    }

    /** Python 方法名白名单：这些名字走 __pyMethod 的 Python 语义，其余保持 JS/Java 原生调用。 */
    private static final Set<String> PY_METHODS = new HashSet<>(Arrays.asList(
            "upper", "lower", "strip", "lstrip", "rstrip", "split", "rsplit", "join", "replace",
            "startswith", "endswith", "find", "rfind", "count", "format", "title", "capitalize",
            "isdigit", "isalpha", "isspace", "zfill", "ljust", "rjust", "center", "encode", "decode",
            "append", "extend", "insert", "remove", "pop", "index", "sort", "reverse", "clear", "copy",
            "keys", "values", "items", "get", "update", "setdefault", "add", "discard",
            "union", "intersection", "difference"
    ));

    /** Python 内置函数 → 垫片函数。 */
    private static final Map<String, String> BUILTINS = new LinkedHashMap<>();

    static {
        BUILTINS.put("len", "__len");
        BUILTINS.put("range", "__range");
        BUILTINS.put("str", "__str");
        BUILTINS.put("repr", "__repr");
        BUILTINS.put("int", "__int");
        BUILTINS.put("float", "__float");
        BUILTINS.put("bool", "__bool");
        BUILTINS.put("list", "__list");
        BUILTINS.put("tuple", "__tuple");
        BUILTINS.put("dict", "__dict");
        BUILTINS.put("set", "__set");
        BUILTINS.put("print", "__print");
        BUILTINS.put("enumerate", "__enumerate");
        BUILTINS.put("zip", "__zip");
        BUILTINS.put("sorted", "__sorted");
        BUILTINS.put("sum", "__sum");
        BUILTINS.put("min", "__min");
        BUILTINS.put("max", "__max");
        BUILTINS.put("abs", "__abs");
        BUILTINS.put("round", "__round");
        BUILTINS.put("isinstance", "__isinstance");
        BUILTINS.put("type", "__type");
        BUILTINS.put("format", "__format");
        BUILTINS.put("Exception", "__Exception");
        BUILTINS.put("ValueError", "__ValueError");
        BUILTINS.put("TypeError", "__TypeError");
        BUILTINS.put("KeyError", "__KeyError");
        BUILTINS.put("RuntimeError", "__RuntimeError");
        BUILTINS.put("IndexError", "__IndexError");
    }

    // ───────────────────────────── 入口 ─────────────────────────────

    public static TranspileResult transpile(String source, String name) {
        TranspileResult result = new TranspileResult(source, "python");
        try {
            Emitter emitter = new Emitter(source, result);
            result.code = emitter.run();
            result.changed = true;
            result.note("已从 Python 转译为 JavaScript（" + name + "）");
        } catch (PyError error) {
            result.code = source;
            result.warn("第 " + error.line + " 行：" + error.getMessage());
        }
        return result;
    }

    private static final class PyError extends RuntimeException {
        final int line;

        PyError(int line, String message) {
            super(message);
            this.line = line;
        }
    }

    // ───────────────────────────── 语句层 ─────────────────────────────

    private static final class Emitter {
        private final TranspileResult result;
        private final List<Line> lines = new ArrayList<>();
        private final Set<String> defined = new HashSet<>();
        private int tryDepth;

        Emitter(String source, TranspileResult result) {
            this.result = result;
            buildLines(source);
        }

        /** 合并续行（括号内换行、反斜杠续行、三引号字符串跨行），并记录原始行号。 */
        private void buildLines(String source) {
            String[] raw = source.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
            int index = 0;
            while (index < raw.length) {
                String first = raw[index];
                int number = index + 1;
                StringBuilder merged = new StringBuilder(first);
                while (index + 1 < raw.length && needsContinuation(merged.toString())) {
                    index++;
                    String nextLine = raw[index];
                    String current = merged.toString().replaceAll("\\s+$", "");
                    if (current.endsWith("\\")) {
                        merged.setLength(0);
                        merged.append(current, 0, current.length() - 1);
                    }
                    merged.append(' ').append(nextLine.trim());
                }
                lines.add(new Line(merged.toString(), number));
                index++;
            }
        }

        String run() {
            collectDefinedNames();
            StringBuilder out = new StringBuilder();
            out.append("// 由 HuHoBot 兼容层从 Python 转译，仅用于在 Rhino 上运行旧扩展。\n");
            int index = parseSuite(out, 0, -1, 0);
            if (index < lines.size()) {
                Line line = lines.get(index);
                if (!line.blank()) throw new PyError(line.number, "缩进不一致：无法解析这一行的层级");
            }
            return out.toString();
        }

        /** 预扫描被定义的名字，避免把用户自定义的 len/str 当成内置函数改写。 */
        private void collectDefinedNames() {
            for (Line line : lines) {
                String text = line.trimmed();
                if (text.startsWith("def ") || text.startsWith("class ")) {
                    String rest = text.substring(text.indexOf(' ') + 1).trim();
                    int cut = rest.length();
                    for (char stop : new char[]{'(', ':', ' '}) {
                        int at = rest.indexOf(stop);
                        if (at >= 0 && at < cut) cut = at;
                    }
                    if (cut > 0) defined.add(rest.substring(0, cut));
                }
            }
        }

        /** 解析一个缩进块；parentIndent 是上一级缩进，块内所有语句必须同一缩进。 */
        private int parseSuite(StringBuilder out, int index, int parentIndent, int depth) {
            if (depth > 60) throw new PyError(lineAt(index).number, "嵌套过深");
            int blockIndent = -1;
            int i = index;
            while (i < lines.size()) {
                Line line = lines.get(i);
                if (line.blank()) {
                    i++;
                    continue;
                }
                if (line.indent <= parentIndent) break;
                if (blockIndent < 0) {
                    blockIndent = line.indent;
                } else if (line.indent != blockIndent) {
                    throw new PyError(line.number, "缩进不一致（这一行 " + line.indent + " 级，块内其它语句 " + blockIndent + " 级）");
                }
                i = parseStatement(out, i, blockIndent, depth);
            }
            return i;
        }

        private int parseStatement(StringBuilder out, int index, int indent, int depth) {
            Line line = lines.get(index);
            String text = line.trimmed();
            int number = line.number;
            String prefix = indentJs(indent);

            if (text.startsWith("#") || text.isEmpty()) return index + 1;
            if (text.startsWith("@")) throw new PyError(number, "不支持装饰器（@decorator）");
            if (text.equals("pass")) return index + 1;
            if (text.startsWith("import ") || text.startsWith("from ")) {
                result.warn("第 " + number + " 行：已忽略 import（内置运行时没有 Python 标准库）");
                return index + 1;
            }
            if (text.startsWith("global ") || text.startsWith("nonlocal ")) return index + 1;
            if (text.startsWith("with ")) throw new PyError(number, "不支持 with 语句");
            if (text.startsWith("def ")) return parseDef(out, index, indent, depth);
            if (text.startsWith("class ")) return parseClass(out, index, indent, depth);
            if (text.startsWith("if ")) return parseIf(out, index, indent, depth);
            if (text.startsWith("while ")) return parseWhile(out, index, indent, depth);
            if (text.startsWith("for ")) return parseFor(out, index, indent, depth);
            if (text.equals("try:")) return parseTry(out, index, indent, depth);

            if (text.startsWith("return")) {
                String value = text.length() > 6 ? text.substring(6).trim() : "";
                out.append(prefix).append(value.isEmpty() ? "return;" : "return " + expr(value, number) + ";").append('\n');
                return index + 1;
            }
            if (text.equals("break")) {
                out.append(prefix).append("break;\n");
                return index + 1;
            }
            if (text.equals("continue")) {
                out.append(prefix).append("continue;\n");
                return index + 1;
            }
            if (text.startsWith("yield")) {
                String value = text.length() > 5 ? text.substring(5).trim() : "";
                out.append(prefix).append(value.isEmpty() ? "yield;" : "yield " + expr(value, number) + ";").append('\n');
                return index + 1;
            }
            if (text.startsWith("raise")) {
                String value = text.substring(5).trim();
                int from = topLevelKeyword(value, "from");
                if (from > 0) value = value.substring(0, from).trim();
                out.append(prefix);
                if (value.isEmpty()) {
                    if (tryDepth == 0) throw new PyError(number, "raise 需要指定异常");
                    out.append("throw __pyLastError;");
                } else {
                    out.append("throw ").append(expr(value, number)).append(";");
                }
                out.append('\n');
                return index + 1;
            }
            if (text.startsWith("assert ")) {
                String rest = text.substring(7).trim();
                String message = "AssertionError";
                int comma = topLevelComma(rest);
                if (comma >= 0) {
                    message = stripQuotes(rest.substring(comma + 1).trim());
                    rest = rest.substring(0, comma).trim();
                }
                out.append(prefix).append("if (!__truth(").append(expr(rest, number))
                        .append(")) throw new Error(\"").append(message.replace("\"", "\\\"")).append("\");\n");
                return index + 1;
            }
            if (text.startsWith("del ")) {
                String target = text.substring(4).trim();
                if (target.contains("[") || target.contains(".")) {
                    out.append(prefix).append("delete ").append(expr(target, number)).append(";\n");
                } else {
                    result.warn("第 " + number + " 行：del 变量改为置空");
                    out.append(prefix).append(target).append(" = undefined;\n");
                }
                return index + 1;
            }
            if (text.startsWith("elif ") || text.equals("else:") || text.startsWith("except") || text.equals("finally:")) {
                throw new PyError(number, "该分支缺少对应的 if / try");
            }

            int assign = assignmentIndex(text);
            if (assign >= 0) {
                boolean compound = assign > 0 && "+-*/%@&|^".indexOf(text.charAt(assign - 1)) >= 0;
                int operatorStart = compound ? assign - 1 : assign;
                String left = text.substring(0, operatorStart).trim();
                String operator = compound ? String.valueOf(text.charAt(operatorStart)) : "";
                String right = text.substring(assign + 1).trim();
                return parseAssignment(out, left, right, operator, indent, number, index);
            }

            if (isStringLiteral(text)) return index + 1;
            out.append(prefix).append(expr(text, number)).append(";\n");
            return index + 1;
        }

        private int parseAssignment(StringBuilder out, String left, String right, String operator,
                                    int indent, int number, int index) {
            String prefix = indentJs(indent);
            if (left.contains(",")) {
                String[] targets = left.split(",");
                StringBuilder names = new StringBuilder();
                for (int i = 0; i < targets.length; i++) {
                    String target = targets[i].trim();
                    if (!target.matches("[A-Za-z_][A-Za-z0-9_]*")) {
                        throw new PyError(number, "不支持的解包目标：" + target);
                    }
                    if (i > 0) names.append(", ");
                    names.append(target);
                }
                out.append(prefix).append("var [").append(names).append("] = ")
                        .append(expr(right, number)).append(";\n");
                return index + 1;
            }
            String jsLeft = left.equals("self") || left.startsWith("self.") ? expr(left, number) : expr(left, number);
            if (operator.isEmpty()) {
                out.append(prefix).append(jsLeft).append(" = ").append(expr(right, number)).append(";\n");
            } else {
                out.append(prefix).append(jsLeft).append(' ').append(operator).append("= ")
                        .append(expr(right, number)).append(";\n");
            }
            return index + 1;
        }

        private int parseDef(StringBuilder out, int index, int indent, int depth) {
            Line line = lines.get(index);
            String text = line.trimmed();
            int number = line.number;
            int open = text.indexOf('(');
            int close = matchParenInText(text, open);
            if (open < 0 || close < 0) throw new PyError(number, "def 语句缺少参数列表");
            String name = text.substring(4, open).trim();
            String params = text.substring(open + 1, close);
            String tail = text.substring(close + 1).trim();
            if (!tail.endsWith(":")) throw new PyError(number, "def 语句缺少冒号");

            Signature signature = parseSignature(params, number);
            boolean generator = blockContainsYield(index + 1, line.indent);
            StringBuilder body = new StringBuilder();
            int next = parseSuite(body, index + 1, line.indent, depth + 1);
            if (next == index + 1) throw new PyError(number, "def 语句没有函数体");

            out.append(indentJs(indent)).append(generator ? "function* " : "function ").append(name)
                    .append("(").append(signature.jsParams).append(") {\n");
            for (String init : signature.defaults) out.append(indentJs(indent + 1)).append(init).append('\n');
            out.append(body);
            out.append(indentJs(indent)).append("}\n");
            return next;
        }

        private int parseClass(StringBuilder out, int index, int indent, int depth) {
            Line line = lines.get(index);
            String header = line.trimmed().substring(6).trim();
            int number = line.number;
            if (!header.endsWith(":")) throw new PyError(number, "class 语句缺少冒号");
            header = header.substring(0, header.length() - 1).trim();
            String name = header;
            String base = "";
            int open = header.indexOf('(');
            if (open >= 0) {
                name = header.substring(0, open).trim();
                base = header.substring(open + 1, matchParenInText(header, open)).trim();
                if (base.contains(",")) throw new PyError(number, "不支持多继承");
            }
            if (!name.matches("[A-Za-z_][A-Za-z0-9_]*")) throw new PyError(number, "非法的类名：" + name);

            int end = classBodyEnd(index + 1, line.indent);
            int initLine = -1;
            for (int i = index + 1; i < end; i++) {
                if (lines.get(i).trimmed().startsWith("def __init__(")) {
                    initLine = i;
                    break;
                }
            }

            StringBuilder ctorBody = new StringBuilder();
            String ctorParams = "";
            if (initLine >= 0) {
                Line init = lines.get(initLine);
                String initText = init.trimmed();
                int pOpen = initText.indexOf('(');
                int pClose = matchParenInText(initText, pOpen);
                Signature signature = parseSignature(initText.substring(pOpen + 1, pClose), init.number);
                ctorParams = signature.jsParams;
                int next = parseSuite(ctorBody, initLine + 1, init.indent, depth + 1);
                if (next <= initLine + 1) throw new PyError(init.number, "__init__ 没有函数体");
                StringBuilder defaults = new StringBuilder();
                for (String value : signature.defaults) defaults.append(indentJs(2)).append(value).append('\n');
                ctorBody.insert(0, defaults);
            }

            out.append(indentJs(indent)).append("function ").append(name).append("(").append(ctorParams).append(") {\n");
            // Python 的类调用不带 new：这里兜住 `Counter(1)` 这种写法
            out.append(indentJs(indent + 1)).append("if (!(this instanceof ").append(name).append(")) return new ")
                    .append(name).append("(").append(ctorParams).append(");\n");
            if (ctorBody.length() == 0 && !base.isEmpty()) {
                out.append(indentJs(indent + 1)).append("__super.apply(this, arguments);\n");
            }
            out.append(ctorBody);
            out.append(indentJs(indent)).append("}\n");
            if (!base.isEmpty()) {
                out.append(indentJs(indent)).append("var __super = ").append(expr(base, number)).append(";\n");
                out.append(indentJs(indent)).append(name).append(".prototype = Object.create(__super.prototype);\n");
                out.append(indentJs(indent)).append(name).append(".prototype.constructor = ").append(name).append(";\n");
            }

            int i = index + 1;
            while (i < end) {
                Line memberLine = lines.get(i);
                if (memberLine.blank()) {
                    i++;
                    continue;
                }
                String memberText = memberLine.trimmed();
                if (memberText.startsWith("def ")) {
                    int mOpen = memberText.indexOf('(');
                    int mClose = matchParenInText(memberText, mOpen);
                    String methodName = memberText.substring(4, mOpen).trim();
                    if (methodName.equals("__init__")) {
                        i = parseSuite(new StringBuilder(), i + 1, memberLine.indent, depth + 1);
                        continue;
                    }
                    Signature signature = parseSignature(memberText.substring(mOpen + 1, mClose), memberLine.number);
                    boolean generator = blockContainsYield(i + 1, memberLine.indent);
                    StringBuilder methodBody = new StringBuilder();
                    int next = parseSuite(methodBody, i + 1, memberLine.indent, depth + 1);
                    if (next == i + 1) throw new PyError(memberLine.number, "方法 " + methodName + " 没有函数体");
                    out.append(indentJs(indent)).append(name).append(".prototype.").append(methodName)
                            .append(" = ").append(generator ? "function* " : "function ")
                            .append("(").append(signature.jsParams).append(") {\n");
                    for (String value : signature.defaults) out.append(indentJs(indent + 1)).append(value).append('\n');
                    out.append(methodBody);
                    out.append(indentJs(indent)).append("};\n");
                    i = next;
                    continue;
                }
                if (memberText.startsWith("pass") || memberText.startsWith("#")) {
                    i++;
                    continue;
                }
                int assign = assignmentIndex(memberText);
                if (assign > 0) {
                    String left = memberText.substring(0, assign).trim();
                    String right = memberText.substring(assign + 1).trim();
                    out.append(indentJs(indent)).append(name).append('.').append(left).append(" = ")
                            .append(expr(right, memberLine.number)).append(";\n");
                    i++;
                    continue;
                }
                throw new PyError(memberLine.number, "类体里只支持方法与赋值：" + memberText);
            }
            return end;
        }

        private int parseIf(StringBuilder out, int index, int indent, int depth) {
            int number = lines.get(index).number;
            String condition = stripColon(lines.get(index).trimmed().substring(3).trim(), number);
            out.append(indentJs(indent)).append("if (__truth(").append(expr(condition, number)).append(")) {\n");
            int next = parseSuite(out, index + 1, indent, depth + 1);
            out.append(indentJs(indent)).append("}");
            while (next < lines.size()) {
                Line line = lines.get(next);
                if (line.blank()) {
                    next++;
                    continue;
                }
                if (line.indent != indent) break;
                String text = line.trimmed();
                if (text.startsWith("elif ")) {
                    String elifCondition = stripColon(text.substring(5).trim(), line.number);
                    out.append(" else if (__truth(").append(expr(elifCondition, line.number)).append(")) {\n");
                    next = parseSuite(out, next + 1, indent, depth + 1);
                    out.append(indentJs(indent)).append("}");
                    continue;
                }
                if (text.equals("else:")) {
                    out.append(" else {\n");
                    next = parseSuite(out, next + 1, indent, depth + 1);
                    out.append(indentJs(indent)).append("}");
                }
                break;
            }
            out.append('\n');
            return next;
        }

        private int parseWhile(StringBuilder out, int index, int indent, int depth) {
            Line line = lines.get(index);
            String condition = stripColon(line.trimmed().substring(6).trim(), line.number);
            out.append(indentJs(indent)).append("while (__truth(").append(expr(condition, line.number)).append(")) {\n");
            int next = parseSuite(out, index + 1, indent, depth + 1);
            out.append(indentJs(indent)).append("}\n");
            return skipLoopElse(next, indent, "while");
        }

        private int parseFor(StringBuilder out, int index, int indent, int depth) {
            Line line = lines.get(index);
            String header = stripColon(line.trimmed().substring(4).trim(), line.number);
            int in = topLevelKeyword(header, "in");
            if (in < 0) throw new PyError(line.number, "for 语句缺少 in");
            String target = header.substring(0, in).trim();
            String iterable = header.substring(in + 2).trim();
            String suffix = String.valueOf(line.number);
            out.append(indentJs(indent)).append("for (var __seq").append(suffix)
                    .append(" = __iter(").append(expr(iterable, line.number)).append("), __i").append(suffix)
                    .append(" = 0; __i").append(suffix).append(" < __seq").append(suffix)
                    .append(".length; __i").append(suffix).append("++) {\n");
            if (target.contains(",")) {
                String[] names = target.split(",");
                StringBuilder pattern = new StringBuilder();
                for (int i = 0; i < names.length; i++) {
                    if (i > 0) pattern.append(", ");
                    pattern.append(names[i].trim());
                }
                out.append(indentJs(indent + 1)).append("var [").append(pattern).append("] = __seq")
                        .append(suffix).append("[__i").append(suffix).append("];\n");
            } else {
                out.append(indentJs(indent + 1)).append("var ").append(target).append(" = __seq")
                        .append(suffix).append("[__i").append(suffix).append("];\n");
            }
            int next = parseSuite(out, index + 1, indent, depth + 1);
            out.append(indentJs(indent)).append("}\n");
            return skipLoopElse(next, indent, "for");
        }

        private int skipLoopElse(int next, int indent, String kind) {
            if (next < lines.size()) {
                Line line = lines.get(next);
                if (!line.blank() && line.indent == indent && line.trimmed().equals("else:")) {
                    result.warn("第 " + line.number + " 行：" + kind + " 的 else 分支已忽略");
                    return parseSuite(new StringBuilder(), next + 1, indent, 0);
                }
            }
            return next;
        }

        /** try / except / else / finally。except 分支按类型链式判断，都不匹配时重新抛出。 */
        private int parseTry(StringBuilder out, int index, int indent, int depth) {
            Line line = lines.get(index);
            int number = line.number;
            StringBuilder body = new StringBuilder();
            tryDepth++;
            int next = parseSuite(body, index + 1, indent, depth + 1);
            tryDepth--;

            List<Handler> handlers = new ArrayList<>();
            StringBuilder elseBody = new StringBuilder();
            StringBuilder finallyBody = new StringBuilder();
            while (next < lines.size()) {
                Line clause = lines.get(next);
                if (clause.blank()) {
                    next++;
                    continue;
                }
                if (clause.indent != indent) break;
                String text = clause.trimmed();
                if (text.startsWith("except")) {
                    String spec = stripColon(text.substring(6).trim(), clause.number);
                    String type = "";
                    String variable = null;
                    if (!spec.isEmpty()) {
                        int as = topLevelKeyword(spec, "as");
                        if (as >= 0) {
                            variable = spec.substring(as + 2).trim();
                            spec = spec.substring(0, as).trim();
                        }
                        if (!spec.isEmpty()) type = expr(spec, clause.number);
                    }
                    StringBuilder handlerBody = new StringBuilder();
                    next = parseSuite(handlerBody, next + 1, indent, depth + 1);
                    handlers.add(new Handler(type, variable, handlerBody.toString()));
                    continue;
                }
                if (text.equals("else:")) {
                    next = parseSuite(elseBody, next + 1, indent, depth + 1);
                    continue;
                }
                if (text.equals("finally:")) {
                    next = parseSuite(finallyBody, next + 1, indent, depth + 1);
                    continue;
                }
                break;
            }

            String prefix = indentJs(indent);
            out.append(prefix).append("try {\n");
            out.append(body);
            if (elseBody.length() > 0) {
                // Python 的 else 只在 try 正常结束时执行；放在 try 末尾，return/异常都会跳过它。
                out.append(elseBody);
            }
            out.append(prefix).append("}");
            if (!handlers.isEmpty()) {
                out.append(" catch (__pyLastError) {\n");
                for (int i = 0; i < handlers.size(); i++) {
                    Handler handler = handlers.get(i);
                    if (i > 0) out.append(prefix).append("} else {\n");
                    if (!handler.type.isEmpty()) {
                        out.append(prefix).append("  if (__isinstance(__pyLastError, ").append(handler.type).append(")) {\n");
                    }
                    if (handler.variable != null) {
                        out.append(prefix).append("    var ").append(handler.variable).append(" = __pyLastError;\n");
                    }
                    out.append(handler.body);
                    if (!handler.type.isEmpty()) out.append(prefix).append("  }\n");
                    if (i < handlers.size() - 1) out.append(prefix).append("  else {\n");
                }
                // 所有 handler 都不匹配时重新抛出
                boolean typed = false;
                for (Handler handler : handlers) if (!handler.type.isEmpty()) typed = true;
                if (typed) {
                    out.append(prefix).append("  else { throw __pyLastError; }\n");
                }
                out.append(prefix).append("}\n");
            }
            if (finallyBody.length() > 0) {
                out.append(prefix).append("finally {\n").append(finallyBody).append(prefix).append("}\n");
            } else {
                out.append('\n');
            }
            return next;
        }

        private static final class Handler {
            final String type;
            final String variable;
            final String body;

            Handler(String type, String variable, String body) {
                this.type = type;
                this.variable = variable;
                this.body = body;
            }
        }

        // ───────────────────────────── 表达式 ─────────────────────────────

        String expr(String source, int line) {
            return new ExprParser(source, line, this).parse();
        }

        boolean isBuiltinShadowed(String name) {
            return defined.contains(name);
        }

        String indentJs(int level) {
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < level; i++) out.append("  ");
            return out.toString();
        }

        boolean blockContainsYield(int from, int indent) {
            for (int i = from; i < lines.size(); i++) {
                Line line = lines.get(i);
                if (line.blank()) continue;
                if (line.indent <= indent) break;
                if (line.trimmed().startsWith("yield")) return true;
            }
            return false;
        }

        int classBodyEnd(int from, int indent) {
            int i = from;
            while (i < lines.size()) {
                Line line = lines.get(i);
                if (line.blank()) {
                    i++;
                    continue;
                }
                if (line.indent <= indent) break;
                i++;
            }
            return i;
        }

        private Line lineAt(int index) {
            if (index < lines.size()) return lines.get(index);
            return lines.isEmpty() ? new Line("", 1) : lines.get(lines.size() - 1);
        }

        private Signature parseSignature(String raw, int line) {
            Signature signature = new Signature();
            List<String> params = splitTopLevel(raw, ',');
            StringBuilder jsParams = new StringBuilder();
            int position = 0;
            for (String param : params) {
                String text = param.trim();
                if (text.isEmpty()) continue;
                if (text.startsWith("**")) {
                    result.warn("第 " + line + " 行：**kwargs 已忽略");
                    continue;
                }
                if (text.startsWith("*")) {
                    String name = text.substring(1).trim();
                    signature.defaults.add("var " + name + " = Array.prototype.slice.call(arguments, " + position + ");");
                    continue;
                }
                int equals = text.indexOf('=');
                String name = equals >= 0 ? text.substring(0, equals).trim() : text;
                String value = equals >= 0 ? text.substring(equals + 1).trim() : null;
                if (name.equals("self") || name.equals("cls")) continue;
                if (jsParams.length() > 0) jsParams.append(", ");
                jsParams.append(name);
                if (value != null) {
                    signature.defaults.add("if (" + name + " === undefined) " + name + " = " + expr(value, line) + ";");
                }
                position++;
            }
            signature.jsParams = jsParams.toString();
            return signature;
        }
    }

    private static final class Signature {
        String jsParams = "";
        final List<String> defaults = new ArrayList<>();
    }

    private static final class Line {
        final String text;
        final int indent;
        final int number;
        private final String trimmed;

        Line(String raw, int number) {
            this.text = raw;
            this.number = number;
            int width = 0;
            for (int i = 0; i < raw.length(); i++) {
                char c = raw.charAt(i);
                if (c == ' ') width++;
                else if (c == '\t') width += 4;
                else break;
            }
            this.indent = width / 4;
            this.trimmed = raw.trim();
        }

        boolean blank() {
            return trimmed.isEmpty() || trimmed.startsWith("#");
        }

        String trimmed() {
            return trimmed;
        }
    }

    // ───────────────────────────── 表达式解析 ─────────────────────────────

    private static final class ExprParser {
        private final List<Tok> tokens;
        private int index;
        private final int line;
        private final Emitter emitter;

        ExprParser(String source, int line, Emitter emitter) {
            this.tokens = lex(source, line);
            this.line = line;
            this.emitter = emitter;
        }

        String parse() {
            String js = conditional();
            if (peek().type != Tok.EOF) {
                throw new PyError(line, "无法解析表达式片段：" + peek().text);
            }
            return js;
        }

        private Tok peek() {
            return tokens.get(index);
        }

        private Tok next() {
            return tokens.get(index++);
        }

        private boolean accept(String text) {
            if (peek().is(text)) {
                index++;
                return true;
            }
            return false;
        }

        private void expect(String text) {
            if (!accept(text)) throw new PyError(line, "期望 " + text + "，实际是 " + peek().text);
        }

        private String conditional() {
            String value = orExpr();
            if (accept("if")) {
                String condition = orExpr();
                expect("else");
                String other = conditional();
                return "(__truth(" + condition + ") ? (" + value + ") : (" + other + "))";
            }
            return value;
        }

        private String orExpr() {
            String value = andExpr();
            while (accept("or")) value = "(" + value + " || " + andExpr() + ")";
            return value;
        }

        private String andExpr() {
            String value = notExpr();
            while (accept("and")) value = "(" + value + " && " + notExpr() + ")";
            return value;
        }

        private String notExpr() {
            if (accept("not")) return "(!__truth(" + notExpr() + "))";
            return comparison();
        }

        private String comparison() {
            List<String> operands = new ArrayList<>();
            List<String> operators = new ArrayList<>();
            operands.add(bitOr());
            while (true) {
                String op = null;
                if (peek().is("==") || peek().is("!=") || peek().is("<") || peek().is(">")
                        || peek().is("<=") || peek().is(">=") || peek().is("is") || peek().is("in")) {
                    op = next().text;
                    if (op.equals("is") && accept("not")) op = "is not";
                } else if (peek().is("not") && index + 1 < tokens.size() && tokens.get(index + 1).is("in")) {
                    index += 2;
                    op = "not in";
                }
                if (op == null) break;
                operators.add(op);
                operands.add(bitOr());
            }
            if (operators.isEmpty()) return operands.get(0);
            StringBuilder out = new StringBuilder("(");
            for (int i = 0; i < operators.size(); i++) {
                if (i > 0) out.append(" && ");
                out.append("(").append(compare(operands.get(i), operators.get(i), operands.get(i + 1))).append(")");
            }
            return out.append(")").toString();
        }

        private String compare(String left, String op, String right) {
            switch (op) {
                case "==": return left + " == " + right;
                case "!=": return left + " != " + right;
                case "<": return left + " < " + right;
                case ">": return left + " > " + right;
                case "<=": return left + " <= " + right;
                case ">=": return left + " >= " + right;
                case "is": return left + " === " + right;
                case "is not": return left + " !== " + right;
                case "in": return "__in(" + left + ", " + right + ")";
                case "not in": return "(!__in(" + left + ", " + right + "))";
                default: throw new PyError(line, "未知比较符 " + op);
            }
        }

        private String bitOr() {
            String value = bitXor();
            while (accept("|")) value = "(" + value + " | " + bitXor() + ")";
            return value;
        }

        private String bitXor() {
            String value = bitAnd();
            while (accept("^")) value = "(" + value + " ^ " + bitAnd() + ")";
            return value;
        }

        private String bitAnd() {
            String value = shift();
            while (accept("&")) value = "(" + value + " & " + shift() + ")";
            return value;
        }

        private String shift() {
            String value = arith();
            while (peek().is("<<") || peek().is(">>")) {
                String op = next().text;
                value = "(" + value + " " + op + " " + arith() + ")";
            }
            return value;
        }

        private String arith() {
            String value = term();
            while (peek().is("+") || peek().is("-")) {
                String op = next().text;
                value = "(" + value + " " + op + " " + term() + ")";
            }
            return value;
        }

        private String term() {
            String value = factor();
            while (peek().is("*") || peek().is("/") || peek().is("//") || peek().is("%") || peek().is("@")) {
                String op = next().text;
                String right = factor();
                switch (op) {
                    case "//": value = "__idiv(" + value + ", " + right + ")"; break;
                    case "%":
                        value = value.trim().startsWith("\"")
                                ? "__modfmt(" + value + ", " + right + ")"
                                : "__mod(" + value + ", " + right + ")";
                        break;
                    case "@": throw new PyError(line, "不支持矩阵乘法 @");
                    default: value = "(" + value + " " + op + " " + right + ")";
                }
            }
            return value;
        }

        private String factor() {
            if (accept("+")) return "(+" + factor() + ")";
            if (accept("-")) return "(-" + factor() + ")";
            if (accept("~")) return "(~" + factor() + ")";
            return power();
        }

        private String power() {
            String base = postfix();
            if (accept("**")) return "__pow(" + base + ", " + factor() + ")";
            return base;
        }

        private String postfix() {
            // super() 需要特殊处理：super().__init__(x) → __super.call(this, x)
            if (peek().is("super") && index + 1 < tokens.size() && tokens.get(index + 1).is("(")) {
                next();
                String args = argumentsBody();
                String value;
                if (accept(".")) {
                    String method = next().text;
                    String callArgs = peek().is("(") ? argumentsBody() : "";
                    value = "__super.prototype." + method + ".call(this"
                            + (callArgs.isEmpty() ? "" : ", " + callArgs) + ")";
                } else {
                    value = "__super.call(this" + (args.isEmpty() ? "" : ", " + args) + ")";
                }
                return continuePostfix(value);
            }
            return continuePostfix(atom());
        }

        private String continuePostfix(String start) {
            String value = start;
            while (true) {
                if (accept(".")) {
                    String name = next().text;
                    if (peek().is("(")) {
                        String args = argumentsBody();
                        if (PY_METHODS.contains(name)) {
                            value = "__pyMethod(" + value + ", \"" + name + "\", [" + args + "])";
                        } else {
                            value = value + "." + name + "(" + args + ")";
                        }
                    } else {
                        value = value + "." + name;
                    }
                    continue;
                }
                if (peek().is("(")) {
                    String args = argumentsBody();
                    value = value + "(" + args + ")";
                    continue;
                }
                if (accept("[")) {
                    value = subscript(value);
                    continue;
                }
                break;
            }
            return value;
        }

        /** 解析括号里的实参（调用方已经消费了左括号），返回逗号分隔的 JS 参数文本。 */
        private String argumentsBody() {
            expect("(");
            List<String> parts = new ArrayList<>();
            Map<String, String> keywords = new LinkedHashMap<>();
            while (!peek().is(")") && peek().type != Tok.EOF) {
                if (peek().type == Tok.NAME && index + 1 < tokens.size() && tokens.get(index + 1).is("=")) {
                    String key = next().text;
                    next();
                    keywords.put(key, conditional());
                } else {
                    parts.add(conditional());
                }
                if (!accept(",")) break;
            }
            expect(")");
            if (!keywords.isEmpty()) {
                StringBuilder object = new StringBuilder("{");
                boolean first = true;
                for (Map.Entry<String, String> entry : keywords.entrySet()) {
                    if (!first) object.append(", ");
                    object.append(entry.getKey()).append(": ").append(entry.getValue());
                    first = false;
                }
                parts.add(object.append("}").toString());
            }
            return String.join(", ", parts);
        }

        private String subscript(String value) {
            int start = index;
            int colon = -1;
            int depth = 0;
            while (true) {
                Tok token = peek();
                if (token.type == Tok.EOF) throw new PyError(line, "下标没有闭合");
                if (token.is("[") || token.is("(") || token.is("{")) depth++;
                if (token.is(")") || token.is("]") || token.is("}")) {
                    if (depth == 0) break;
                    depth--;
                }
                if (token.is(":") && depth == 0 && colon < 0) colon = index;
                index++;
            }
            int end = index;
            expect("]");
            List<Tok> slice = tokens.subList(start, end);
            if (colon >= 0) {
                List<List<Tok>> pieces = new ArrayList<>();
                List<Tok> current = new ArrayList<>();
                int bracket = 0;
                for (Tok token : slice) {
                    if (token.is("(") || token.is("[") || token.is("{")) bracket++;
                    if (token.is(")") || token.is("]") || token.is("}")) bracket--;
                    if (token.is(":") && bracket == 0) {
                        pieces.add(current);
                        current = new ArrayList<>();
                        continue;
                    }
                    current.add(token);
                }
                pieces.add(current);
                String[] parts = new String[3];
                for (int i = 0; i < 3; i++) {
                    parts[i] = i < pieces.size() ? subExpression(pieces.get(i)) : "undefined";
                }
                return "__slice(" + value + ", " + parts[0] + ", " + parts[1] + ", " + parts[2] + ")";
            }
            String key = subExpression(slice);
            // 负数下标走 __getitem（Python 从尾部数），其余保持原生下标
            if (!slice.isEmpty() && slice.get(0).is("-")) return "__getitem(" + value + ", " + key + ")";
            return value + "[" + key + "]";
        }

        private String subExpression(List<Tok> slice) {
            if (slice.isEmpty()) return "undefined";
            StringBuilder text = new StringBuilder();
            for (Tok token : slice) text.append(token.text).append(' ');
            return new ExprParser(text.toString(), line, emitter).parse();
        }

        private String atom() {
            Tok token = peek();
            if (token.type == Tok.NUMBER) {
                next();
                String text = token.text.replace("_", "");
                if (text.endsWith("j") || text.endsWith("J")) throw new PyError(line, "不支持复数");
                return text;
            }
            if (token.type == Tok.STRING) {
                next();
                List<String> parts = new ArrayList<>();
                parts.add(stringLiteral(token.text));
                while (peek().type == Tok.STRING) parts.add(stringLiteral(next().text));
                return parts.size() == 1 ? parts.get(0) : "(" + String.join(" + ", parts) + ")";
            }
            if (token.type == Tok.NAME) {
                next();
                if (token.text.equals("True")) return "true";
                if (token.text.equals("False")) return "false";
                if (token.text.equals("None")) return "null";
                if (token.text.equals("self") || token.text.equals("cls")) return "this";
                if (token.text.equals("lambda")) return lambda();
                String builtin = BUILTINS.get(token.text);
                if (builtin != null && !emitter.isBuiltinShadowed(token.text)) return builtin;
                return token.text;
            }
            if (token.is("(")) {
                next();
                if (accept(")")) return "[]";
                String first = conditional();
                if (peek().is(",")) {
                    List<String> items = new ArrayList<>();
                    items.add(first);
                    while (accept(",")) {
                        if (peek().is(")")) break;
                        items.add(conditional());
                    }
                    expect(")");
                    return "[" + String.join(", ", items) + "]";
                }
                expect(")");
                return "(" + first + ")";
            }
            if (token.is("[")) {
                next();
                if (accept("]")) return "[]";
                String first = conditional();
                if (peek().is("for")) return comprehension(first, "]", "[");
                List<String> items = new ArrayList<>();
                items.add(first);
                while (accept(",")) {
                    if (peek().is("]")) break;
                    items.add(conditional());
                }
                expect("]");
                return "[" + String.join(", ", items) + "]";
            }
            if (token.is("{")) {
                next();
                if (accept("}")) return "{}";
                String first = conditional();
                if (accept(":")) {
                    String value = conditional();
                    if (peek().is("for")) {
                        String pair = "[" + first + ", " + value + "]";
                        return "__fromPairs(" + comprehension(pair, "}", "{") + ")";
                    }
                    List<String> keys = new ArrayList<>();
                    List<String> values = new ArrayList<>();
                    keys.add(first);
                    values.add(value);
                    while (accept(",")) {
                        if (peek().is("}")) break;
                        keys.add(conditional());
                        expect(":");
                        values.add(conditional());
                    }
                    expect("}");
                    StringBuilder out = new StringBuilder("{");
                    for (int i = 0; i < keys.size(); i++) {
                        if (i > 0) out.append(", ");
                        out.append("[").append(keys.get(i)).append("]: ").append(values.get(i));
                    }
                    return out.append("}").toString();
                }
                List<String> items = new ArrayList<>();
                items.add(first);
                while (accept(",")) {
                    if (peek().is("}")) break;
                    items.add(conditional());
                }
                expect("}");
                return "__set([" + String.join(", ", items) + "])";
            }
            throw new PyError(line, "无法解析的表达式：" + token.text);
        }

        private String lambda() {
            List<String> params = new ArrayList<>();
            while (!peek().is(":")) {
                Tok token = next();
                if (token.type == Tok.EOF) throw new PyError(line, "lambda 缺少冒号");
                if (token.is(",")) continue;
                params.add(token.text);
            }
            expect(":");
            return "function (" + String.join(", ", params) + ") { return " + conditional() + "; }";
        }

        /** 列表/字典推导式：__iter(...).filter(...).map(...)。 */
        private String comprehension(String element, String close, String open) {
            expect("for");
            StringBuilder name = new StringBuilder();
            while (!peek().is("in") && peek().type != Tok.EOF) name.append(next().text);
            expect("in");
            String target = name.toString().trim();
            String iterable = conditional();
            String filter = null;
            if (accept("if")) filter = conditional();
            int guard = 0;
            while (!peek().is(close) && peek().type != Tok.EOF) {
                if (peek().is("for") && guard == 0) {
                    emitter.result.warn("第 " + line + " 行：多层推导式已按单层处理");
                }
                guard++;
                next();
            }
            expect(close);
            String param = target.contains(",") ? "[" + target + "]" : target;
            String source = "__iter(" + iterable + ")";
            if (filter != null) source += ".filter(function (" + param + ") { return __truth(" + filter + "); })";
            return source + ".map(function (" + param + ") { return " + element + "; })";
        }

        private String stringLiteral(String raw) {
            int i = 0;
            boolean formatted = false;
            boolean rawString = false;
            while (i < raw.length() && "rRbBuUfF".indexOf(raw.charAt(i)) >= 0) {
                char prefix = Character.toLowerCase(raw.charAt(i));
                if (prefix == 'f') formatted = true;
                if (prefix == 'r') rawString = true;
                i++;
            }
            String quote = raw.substring(i);
            boolean triple = quote.startsWith("\"\"\"") || quote.startsWith("'''");
            String delimiter = triple ? quote.substring(0, 3) : quote.substring(0, 1);
            String content = quote.substring(delimiter.length(), quote.length() - delimiter.length());
            if (formatted) return fString(content);
            if (triple) content = content.replace("\n", "\\n");
            if (rawString) {
                return "\"" + content.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\"";
            }
            return "\"" + content.replace("\n", "\\n").replace("\"", "\\\"") + "\"";
        }

        /** f-string：拆成「字面量 + __str(表达式)」的拼接，带格式说明的走 __format。 */
        private String fString(String content) {
            StringBuilder out = new StringBuilder("(");
            StringBuilder literal = new StringBuilder();
            boolean first = true;
            int i = 0;
            while (i < content.length()) {
                char c = content.charAt(i);
                if (c == '{') {
                    if (i + 1 < content.length() && content.charAt(i + 1) == '{') {
                        literal.append('{');
                        i += 2;
                        continue;
                    }
                    int depth = 1;
                    int j = i + 1;
                    char quote = 0;
                    while (j < content.length() && depth > 0) {
                        char inner = content.charAt(j);
                        if (quote != 0) {
                            if (inner == '\\') j++;
                            else if (inner == quote) quote = 0;
                        } else if (inner == '\'' || inner == '"') {
                            quote = inner;
                        } else if (inner == '{') {
                            depth++;
                        } else if (inner == '}') {
                            depth--;
                        }
                        j++;
                    }
                    String body = content.substring(i + 1, j - 1);
                    String spec = null;
                    int colon = topLevelChar(body, ':');
                    if (colon >= 0) {
                        spec = body.substring(colon + 1).trim();
                        body = body.substring(0, colon);
                    }
                    body = body.replaceAll("![rsa]$", "").trim();
                    String value = new ExprParser(body, line, emitter).parse();
                    if (literal.length() > 0) {
                        if (!first) out.append(" + ");
                        out.append("\"").append(literal.toString().replace("\"", "\\\"")).append("\"");
                        literal.setLength(0);
                        first = false;
                    }
                    if (!first) out.append(" + ");
                    if (spec != null && !spec.isEmpty()) {
                        out.append("__format(").append(value).append(", \"").append(spec.replace("\"", "\\\"")).append("\")");
                    } else {
                        out.append("__str(").append(value).append(")");
                    }
                    first = false;
                    i = j;
                    continue;
                }
                if (c == '}' && i + 1 < content.length() && content.charAt(i + 1) == '}') {
                    literal.append('}');
                    i += 2;
                    continue;
                }
                literal.append(c);
                i++;
            }
            if (literal.length() > 0) {
                if (!first) out.append(" + ");
                out.append("\"").append(literal.toString().replace("\"", "\\\"")).append("\"");
            }
            if (first) out.append("\"\"");
            return out.append(")").toString();
        }
    }

    // ───────────────────────────── 词法 ─────────────────────────────

    private static final class Tok {
        static final String NAME = "name", NUMBER = "number", STRING = "string", OP = "op", EOF = "eof";
        final String type;
        final String text;

        Tok(String type, String text) {
            this.type = type;
            this.text = text;
        }

        boolean is(String value) {
            return text.equals(value);
        }
    }

    private static List<Tok> lex(String source, int line) {
        List<Tok> tokens = new ArrayList<>();
        int i = 0;
        while (i < source.length()) {
            char c = source.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }
            if (c == '#') break;
            if (Character.isDigit(c) || (c == '.' && i + 1 < source.length() && Character.isDigit(source.charAt(i + 1)))) {
                int start = i;
                while (i < source.length() && (Character.isLetterOrDigit(source.charAt(i)) || source.charAt(i) == '.'
                        || source.charAt(i) == '_' || ((source.charAt(i) == '+' || source.charAt(i) == '-')
                        && i > start && (source.charAt(i - 1) == 'e' || source.charAt(i - 1) == 'E')))) {
                    i++;
                }
                tokens.add(new Tok(Tok.NUMBER, source.substring(start, i)));
                continue;
            }
            if (Character.isLetter(c) || c == '_') {
                int start = i;
                while (i < source.length() && (Character.isLetterOrDigit(source.charAt(i)) || source.charAt(i) == '_')) i++;
                String name = source.substring(start, i);
                if (i < source.length() && (source.charAt(i) == '\'' || source.charAt(i) == '"')
                        && name.matches("(?i)[rubf]{1,2}")) {
                    int end = stringEnd(source, i);
                    tokens.add(new Tok(Tok.STRING, name + source.substring(i, end)));
                    i = end;
                    continue;
                }
                tokens.add(new Tok(Tok.NAME, name));
                continue;
            }
            if (c == '\'' || c == '"') {
                int end = stringEnd(source, i);
                tokens.add(new Tok(Tok.STRING, source.substring(i, end)));
                i = end;
                continue;
            }
            String[] multi = {"**=", "//=", ">>=", "<<=", "==", "!=", "<=", ">=", "**", "//", "<<", ">>", "->", ":=", "+=", "-=", "*=", "/=", "%=", "&=", "|=", "^="};
            String matched = null;
            for (String candidate : multi) {
                if (source.startsWith(candidate, i)) {
                    matched = candidate;
                    break;
                }
            }
            if (matched != null) {
                tokens.add(new Tok(Tok.OP, matched));
                i += matched.length();
                continue;
            }
            if ("+-*/%@<>=!&|^~()[]{}.,:".indexOf(c) >= 0) {
                tokens.add(new Tok(Tok.OP, String.valueOf(c)));
                i++;
                continue;
            }
            throw new PyError(line, "无法识别的字符：" + c);
        }
        tokens.add(new Tok(Tok.EOF, ""));
        return tokens;
    }

    private static int stringEnd(String source, int start) {
        char quote = source.charAt(start);
        boolean triple = source.startsWith(String.valueOf(quote).repeat(3), start);
        int i = start + (triple ? 3 : 1);
        while (i < source.length()) {
            char c = source.charAt(i);
            if (c == '\\') {
                i += 2;
                continue;
            }
            if (triple) {
                if (source.startsWith(String.valueOf(quote).repeat(3), i)) return i + 3;
            } else if (c == quote) {
                return i + 1;
            }
            i++;
        }
        return source.length();
    }

    // ───────────────────────────── 文本工具 ─────────────────────────────

    private static boolean needsContinuation(String text) {
        int depth = 0;
        char quote = 0;
        boolean triple = false;
        char tripleQuote = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (triple) {
                if (c == '\\') {
                    i++;
                } else if (text.startsWith(String.valueOf(tripleQuote).repeat(3), i)) {
                    triple = false;
                    i += 2;
                }
                continue;
            }
            if (quote != 0) {
                if (c == '\\') i++;
                else if (c == quote) quote = 0;
                continue;
            }
            if (c == '#') break;
            if (c == '\'' || c == '"') {
                if (text.startsWith(String.valueOf(c).repeat(3), i)) {
                    triple = true;
                    tripleQuote = c;
                    i += 2;
                } else {
                    quote = c;
                }
                continue;
            }
            if (c == '(' || c == '[' || c == '{') depth++;
            else if (c == ')' || c == ']' || c == '}') depth--;
        }
        return depth > 0 || triple || text.trim().endsWith("\\");
    }

    private static int matchParenInText(String text, int open) {
        if (open < 0) return -1;
        int depth = 0;
        char quote = 0;
        for (int i = open; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote != 0) {
                if (c == '\\') i++;
                else if (c == quote) quote = 0;
                continue;
            }
            if (c == '\'' || c == '"') {
                quote = c;
                continue;
            }
            if (c == '(' || c == '[' || c == '{') depth++;
            else if (c == ')' || c == ']' || c == '}') {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    private static String stripColon(String text, int line) {
        String value = text.trim();
        if (!value.endsWith(":")) throw new PyError(line, "语句缺少冒号");
        return value.substring(0, value.length() - 1).trim();
    }

    private static int topLevelComma(String text) {
        int depth = 0;
        char quote = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote != 0) {
                if (c == '\\') i++;
                else if (c == quote) quote = 0;
                continue;
            }
            if (c == '\'' || c == '"') {
                quote = c;
                continue;
            }
            if (c == '(' || c == '[' || c == '{') depth++;
            else if (c == ')' || c == ']' || c == '}') depth--;
            else if (c == ',' && depth == 0) return i;
        }
        return -1;
    }

    private static int topLevelChar(String text, char target) {
        int depth = 0;
        char quote = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote != 0) {
                if (c == '\\') i++;
                else if (c == quote) quote = 0;
                continue;
            }
            if (c == '\'' || c == '"') {
                quote = c;
                continue;
            }
            if (c == '(' || c == '[' || c == '{') depth++;
            else if (c == ')' || c == ']' || c == '}') depth--;
            else if (c == target && depth == 0) return i;
        }
        return -1;
    }

    private static int topLevelKeyword(String text, String keyword) {
        int depth = 0;
        char quote = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote != 0) {
                if (c == '\\') i++;
                else if (c == quote) quote = 0;
                continue;
            }
            if (c == '\'' || c == '"') {
                quote = c;
                continue;
            }
            if (c == '(' || c == '[' || c == '{') depth++;
            else if (c == ')' || c == ']' || c == '}') depth--;
            else if (depth == 0 && text.startsWith(keyword, i)
                    && (i == 0 || !Character.isJavaIdentifierPart(text.charAt(i - 1)))
                    && (i + keyword.length() >= text.length() || !Character.isJavaIdentifierPart(text.charAt(i + keyword.length())))) {
                return i;
            }
        }
        return -1;
    }

    private static List<String> splitTopLevel(String text, char separator) {
        List<String> parts = new ArrayList<>();
        int depth = 0;
        char quote = 0;
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote != 0) {
                current.append(c);
                if (c == '\\' && i + 1 < text.length()) current.append(text.charAt(++i));
                else if (c == quote) quote = 0;
                continue;
            }
            if (c == '\'' || c == '"') {
                quote = c;
                current.append(c);
                continue;
            }
            if (c == '(' || c == '[' || c == '{') depth++;
            if (c == ')' || c == ']' || c == '}') depth--;
            if (c == separator && depth == 0) {
                parts.add(current.toString());
                current.setLength(0);
                continue;
            }
            current.append(c);
        }
        if (current.length() > 0) parts.add(current.toString());
        return parts;
    }

    private static boolean isStringLiteral(String text) {
        String value = text.trim();
        int i = 0;
        while (i < value.length() && "rRbBuUfF".indexOf(value.charAt(i)) >= 0) i++;
        return i < value.length() && (value.charAt(i) == '\'' || value.charAt(i) == '"');
    }

    private static String stripQuotes(String text) {
        String value = text.trim();
        if (value.length() >= 2 && (value.startsWith("\"") || value.startsWith("'"))) {
            return value.substring(1, value.length() - 1);
        }
        return value;
    }

    private static int assignmentIndex(String text) {
        int depth = 0;
        char quote = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote != 0) {
                if (c == '\\') i++;
                else if (c == quote) quote = 0;
                continue;
            }
            if (c == '\'' || c == '"') {
                quote = c;
                continue;
            }
            if (c == '(' || c == '[' || c == '{') depth++;
            else if (c == ')' || c == ']' || c == '}') depth--;
            else if (c == '=' && depth == 0) {
                char before = i > 0 ? text.charAt(i - 1) : ' ';
                char after = i + 1 < text.length() ? text.charAt(i + 1) : ' ';
                if (after == '=' || before == '=' || before == '!' || before == '<' || before == '>') {
                    if (after == '=') i++;
                    continue;
                }
                return i;
            }
        }
        return -1;
    }
}
