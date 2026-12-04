package agent.spigot.scripting.compat;

/**
 * 扩展兼容层的入口。
 *
 * <p>三种语言的处境并不一样，这里统一成一个 {@link #prepare} 调用：
 *
 * <table border="1">
 *   <caption>转译结论</caption>
 *   <tr><th>语言</th><th>主包现在用什么跑</th><th>兼容层做什么</th></tr>
 *   <tr><td>JavaScript</td><td>Rhino 1.9.1（可选旧 GraalJS 引擎）</td><td>把 class / async-await 降级</td></tr>
 *   <tr><td>Lua</td><td>LuaJ 3.0.1（Lua 5.2，和旧版一致）</td><td>无需转译，只做清理与 5.3 语法提示</td></tr>
 *   <tr><td>Python</td><td>没有引擎（1.24 起移除）</td><td>把 Python 子集转译成 JS，在 Rhino 上跑</td></tr>
 * </table>
 */
public final class ScriptCompat {

    /** 脚本语言。 */
    public enum Lang {
        JS(".js", "JavaScript"),
        LUA(".lua", "Lua"),
        PYTHON(".py", "Python"),
        JAVA(".java", "Java");

        public final String extension;
        public final String displayName;

        Lang(String extension, String displayName) {
            this.extension = extension;
            this.displayName = displayName;
        }

        public static Lang of(String extension) {
            String lower = extension == null ? "" : extension.toLowerCase();
            for (Lang lang : values()) {
                if (lang.extension.equals(lower)) return lang;
            }
            return JS;
        }
    }

    private ScriptCompat() {
    }

    /**
     * 按语言准备源码。
     *
     * @param lang   语言
     * @param source 原始源码
     * @param name   扩展名，仅用于日志与错误信息
     * @return 处理结果；{@code code} 是真正要交给引擎执行的代码
     */
    public static TranspileResult prepare(Lang lang, String source, String name) {
        switch (lang) {
            case PYTHON:
                return PythonTranspiler.transpile(source, name);
            case LUA:
                return LuaCompat.prepare(source);
            case JS:
            default:
                return JsDownlevel.downlevel(source);
        }
    }

    /** Python 转译后需要先执行这段垫片。 */
    public static String pythonPrelude() {
        return PyRuntime.pythonPrelude();
    }

    /** async/await 降级后需要 {@code __awaitRun}。 */
    public static String awaitPrelude() {
        return PyRuntime.AWAIT_RUNTIME;
    }

    /** Lua 5.3+ 标准库兜底。 */
    public static String luaPrelude() {
        return LuaCompat.RUNTIME;
    }

    /**
     * 是否需要把源码交给 Rhino 而不是原生引擎。
     *
     * <p>Python 永远走 Rhino（没有 Python 引擎）；JS 在没有旧 GraalJS 引擎时走 Rhino；
     * Lua 始终走 LuaJ。
     */
    public static boolean runsOnRhino(Lang lang, boolean graalJsAvailable) {
        if (lang == Lang.PYTHON) return true;
        if (lang == Lang.JS) return !graalJsAvailable;
        return false;
    }
}
