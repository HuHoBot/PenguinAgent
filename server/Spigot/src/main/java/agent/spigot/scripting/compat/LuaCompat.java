package agent.spigot.scripting.compat;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lua 扩展的兼容处理。
 *
 * <p>结论先说：<b>Lua 不需要转译</b>。Lua 扩展一直跑在 LuaJ 3.0.1（Lua 5.2）上，
 * 从 1.14 到现在没有换过引擎，旧脚本本来就能直接加载。这里只做三件小事：
 *
 * <ol>
 *   <li>去掉 shebang（{@code #!/usr/bin/env lua}）——LuaJ 会把它当语法错误</li>
 *   <li>去掉 Lua 5.4 的 {@code <const>} / {@code <close>} 属性标注</li>
 *   <li>补几个 Lua 5.3+ 才有的标准库函数（{@code table.move}、{@code math.type}、
 *       {@code utf8} 兜底），让从 5.3 文档抄来的写法不至于直接 nil 报错</li>
 * </ol>
 *
 * <p>真正的 Lua 5.3 语法（{@code //}、位运算符、{@code goto}）没法安全地改写——
 * 它们会改变运算优先级，猜错比报错更糟。所以这里只<b>定位并报告</b>，
 * 由服主决定是改脚本还是换引擎。
 */
public final class LuaCompat {

    private static final Pattern ATTRIBUTE = Pattern.compile("<\\s*(const|close)\\s*>");
    private static final Pattern GOTO = Pattern.compile("(?m)^\\s*goto\\s+[A-Za-z_]");
    private static final Pattern LABEL = Pattern.compile("::\\s*[A-Za-z_][A-Za-z0-9_]*\\s*::");

    private LuaCompat() {
    }

    /** 5.3+ 标准库兜底：LuaJ 是 5.2，这些函数不存在。 */
    public static final String RUNTIME = String.join("\n",
            "table.move = table.move or function(a1, f, e, t, a2)",
            "  a2 = a2 or a1",
            "  if e >= f then",
            "    if t > f then for i = e, f, -1 do a2[t + i - f] = a1[i] end",
            "    else for i = f, e do a2[t + i - f] = a1[i] end end",
            "  end",
            "  return a2",
            "end",
            "math.type = math.type or function(v)",
            "  if type(v) ~= 'number' then return nil end",
            "  return math.floor(v) == v and 'integer' or 'float'",
            "end",
            "math.tointeger = math.tointeger or function(v)",
            "  if type(v) ~= 'number' then return nil end",
            "  return math.floor(v) == v and math.floor(v) or nil",
            "end",
            "utf8 = utf8 or {",
            "  char = function(...) local out = {} for _, c in ipairs({...}) do out[#out + 1] = string.char(c) end return table.concat(out) end,",
            "  len = function(s) return #s end,",
            "  codes = function(s) local i = 1 return function() if i > #s then return nil end local c = string.byte(s, i) i = i + 1 return i - 1, c end end,",
            "}",
            ""
    );

    /** 处理一个 Lua 源文件；返回可直接交给 LuaJ 的代码与说明。 */
    public static TranspileResult prepare(String source) {
        TranspileResult result = new TranspileResult(source, "lua");
        String code = source;

        if (code.startsWith("#!")) {
            int newline = code.indexOf('\n');
            code = newline < 0 ? "" : code.substring(newline + 1);
            result.note("已去掉 shebang");
        }
        Matcher attribute = ATTRIBUTE.matcher(code);
        if (attribute.find()) {
            code = attribute.replaceAll("");
            result.note("已去掉 Lua 5.4 的 <const>/<close> 标注");
        }

        List<String> problems = new ArrayList<>();
        if (code.contains("//")) {
            problems.add("整除运算符 // 是 Lua 5.3+ 语法，LuaJ 3.0.1 不支持，请改成 math.floor(a / b)");
        }
        if (GOTO.matcher(code).find() || LABEL.matcher(code).find()) {
            problems.add("goto / ::label:: 是 Lua 5.2+ 语法但 LuaJ 3.0.1 不支持，请改用循环或函数");
        }
        if (hasBitwise(code)) {
            problems.add("位运算符 & | ~ << >> 是 Lua 5.3+ 语法，请改用 bit32.band / bor / bxor / lshift / rshift");
        }
        for (String problem : problems) result.warn(problem);

        if (!code.equals(source)) {
            result.code = code;
            result.changed = true;
        }
        return result;
    }

    /** 粗略判断是否用了 5.3 位运算符：跳过字符串与注释后找裸符号。 */
    private static boolean hasBitwise(String code) {
        int i = 0;
        while (i < code.length()) {
            char c = code.charAt(i);
            if (c == '-' && i + 1 < code.length() && code.charAt(i + 1) == '-') {
                int end = code.indexOf('\n', i);
                i = end < 0 ? code.length() : end;
                continue;
            }
            if (c == '\'' || c == '"') {
                char quote = c;
                i++;
                while (i < code.length() && code.charAt(i) != quote) {
                    if (code.charAt(i) == '\\') i++;
                    i++;
                }
                i++;
                continue;
            }
            if (c == '[' && i + 1 < code.length() && code.charAt(i + 1) == '[') {
                int end = code.indexOf("]]", i + 2);
                i = end < 0 ? code.length() : end + 2;
                continue;
            }
            if (c == '&' || c == '|' || c == '~' || (c == '<' && i + 1 < code.length() && code.charAt(i + 1) == '<')
                    || (c == '>' && i + 1 < code.length() && code.charAt(i + 1) == '>')) {
                // ~= 是 Lua 5.2 就有的不等于，不算位运算
                if (c == '~' && i + 1 < code.length() && code.charAt(i + 1) == '=') {
                    i += 2;
                    continue;
                }
                return true;
            }
            i++;
        }
        return false;
    }
}
