package agentcheck

import agent.spigot.scripting.compat.JsDownlevel
import agent.spigot.scripting.compat.LuaCompat
import agent.spigot.scripting.compat.PythonTranspiler
import agent.spigot.scripting.compat.ScriptCompat
import org.mozilla.javascript.Context
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 扩展兼容层的回归测试：转译结果必须能在真实 Rhino 上跑出预期值。
 *
 * 这里不碰 Bukkit，只验证「Python / 新语法 JS 能不能变成 Rhino 能执行的代码」。
 */
class CompatTranspileTest {

    private fun runJs(code: String, python: Boolean): List<String> {
        val cx = Context.enter()
        try {
            cx.setLanguageVersion(Context.VERSION_ES6)
            cx.setOptimizationLevel(-1)
            val scope = cx.initStandardObjects()
            cx.evaluateString(scope,
                "var __out=[];var Bird={log:function(){__out.push(Array.prototype.slice.call(arguments).join(' '));}};",
                "stub", 1, null)
            cx.evaluateString(scope, if (python) ScriptCompat.pythonPrelude() else ScriptCompat.awaitPrelude(),
                "runtime", 1, null)
            cx.evaluateString(scope, code, "addon", 1, null)
            cx.processMicrotasks()
            val joined = cx.evaluateString(scope, "__out.join('|')", "read", 1, null).toString()
            return if (joined.isEmpty()) emptyList() else joined.split('|')
        } finally {
            Context.exit()
        }
    }

    private fun python(source: String): List<String> {
        val result = PythonTranspiler.transpile(source, "test")
        assertTrue(result.changed, "转译应当成功：" + result.warnings())
        return runJs(result.code, python = true)
    }

    @Test
    fun pythonBuiltinsAndLoops() {
        val out = python(
            """
            items = [1, 2, 3]
            items.append(4)
            Bird.log(str(len(items)), str(sum(items)))
            for i in range(3):
                Bird.log("i", str(i))
            """.trimIndent()
        )
        assertEquals(listOf("4 10", "i 0", "i 1", "i 2"), out)
    }

    @Test
    fun pythonClassFStringAndExceptions() {
        val out = python(
            """
            class Counter:
                def __init__(self, start=0):
                    self.value = start

                def add(self, n):
                    self.value += n
                    return self.value

            c = Counter(10)
            Bird.log(f"value={c.add(5)}", c.describe() if False else "ok")
            try:
                raise ValueError("boom")
            except ValueError as e:
                Bird.log("caught", str(e))
            """.trimIndent()
        )
        assertEquals(listOf("value=15 ok", "caught boom"), out)
    }

    @Test
    fun pythonStringsAndSlices() {
        val out = python(
            """
            text = " Hello World "
            Bird.log(text.strip().lower(), str(len(text)))
            words = text.split()
            Bird.log(words[0], words[-1])
            Bird.log(str([1, 2, 3, 4][1:3]))
            """.trimIndent()
        )
        assertEquals(listOf("hello world 13", "Hello World", "[2, 3]"), out)
    }

    @Test
    fun jsClassDownlevelRuns() {
        val source = """
            class Animal {
              constructor(name) { this.name = name; }
              speak() { return this.name + " makes a sound"; }
              get label() { return "[" + this.name + "]"; }
              static create(n) { return new Animal(n); }
            }
            class Dog extends Animal {
              constructor(name) { super(name); this.kind = "dog"; }
              speak() { return super.speak() + " (woof)"; }
            }
            const d = new Dog("Rex");
            Bird.log(d.speak(), d.label, d.kind, Dog.create("Base").name);
        """.trimIndent()
        val result = JsDownlevel.downlevel(source)
        assertTrue(!result.code.contains("class "), "class 应当被改写")
        assertEquals(listOf("Rex makes a sound (woof) [Rex] dog Base"), runJs(result.code, python = false))
    }

    @Test
    fun jsAsyncAwaitRuns() {
        val source = """
            async function load() {
              const value = await Promise.resolve(42);
              return value + 1;
            }
            const later = async () => {
              const a = await load();
              return a + 1;
            };
            load().then(function (v) { Bird.log("load", v); });
            later().then(function (v) { Bird.log("later", v); });
        """.trimIndent()
        val result = JsDownlevel.downlevel(source)
        assertTrue(!result.code.contains("async "), "async 应当被改写")
        assertEquals(listOf("load 43", "later 44"), runJs(result.code, python = false))
    }


    @Test
    fun legacyPythonAddonShape() {
        // 1.23 文档里的 Python 示例：函数当回调、Java 对象方法调用、str() 拼接
        val source = """
            def on_join(event):
                player = event.getPlayer()
                Bird.tell(player, "&a欢迎, &f" + player.getName())

            def on_hello(sender, label, args):
                Bird.tell(sender, "&e你好, " + sender.getName())

            Bird.onEvent("org.bukkit.event.player.PlayerJoinEvent", on_join)
            Bird.onCommand("hello", "huhobot.command", on_hello)
            Bird.registerBotCommand(Bird.addonName(), "欢迎", "say {name} 说: {params}")

            def tick():
                Bird.broadcast("&7当前在线 &f" + str(Bird.getOnlineCount()) + "&7 人")

            Bird.runTaskTimer(tick, 20, 20 * 30)

            if __name__ == "__main__":
                Bird.log("ready", str(len([1, 2, 3])))
        """.trimIndent()
        val result = PythonTranspiler.transpile(source, "legacy")
        assertTrue(result.changed, result.warnings().toString())
        val cx = Context.enter()
        try {
            cx.setLanguageVersion(Context.VERSION_ES6)
            cx.setOptimizationLevel(-1)
            val scope = cx.initStandardObjects()
            cx.evaluateString(scope, """
                var calls = [];
                var Bird = {
                  log: function () { calls.push("log:" + Array.prototype.slice.call(arguments).join(" ")); },
                  onEvent: function (name, cb) { calls.push("event:" + name + ":" + typeof cb); },
                  onCommand: function (name, perm, cb) { calls.push("cmd:" + name + ":" + typeof cb); },
                  registerBotCommand: function (a, b, c) { calls.push("panel:" + a + ":" + b); },
                  runTaskTimer: function (cb, d, p) { calls.push("timer:" + typeof cb + ":" + d + ":" + p); },
                  broadcast: function (m) { calls.push("say:" + m); },
                  tell: function () {},
                  addonName: function () { return "legacy"; },
                  getOnlineCount: function () { return 7; }
                };
            """.trimIndent(), "stub", 1, null)
            cx.evaluateString(scope, ScriptCompat.pythonPrelude(), "runtime", 1, null)
            cx.evaluateString(scope, result.code, "addon", 1, null)
            cx.processMicrotasks()
            val calls = cx.evaluateString(scope, "calls.join('|')", "read", 1, null).toString()
            assertTrue(calls.contains("event:org.bukkit.event.player.PlayerJoinEvent:function"), calls)
            assertTrue(calls.contains("cmd:hello:function"), calls)
            assertTrue(calls.contains("panel:legacy:欢迎"), calls)
            assertTrue(calls.contains("timer:function:20:600"), calls)
            assertTrue(calls.contains("log:ready 3"), calls)
        } finally {
            Context.exit()
        }
    }

    @Test
    fun unsupportedSyntaxIsReported() {
        val pythonResult = PythonTranspiler.transpile("with open('x') as f:\n    pass", "test")
        assertTrue(!pythonResult.changed)
        assertTrue(pythonResult.warnings().first().contains("with"))

        val luaResult = LuaCompat.prepare("local x = 7 // 2\n")
        assertTrue(luaResult.warnings().any { it.contains("//") })

        val jsResult = JsDownlevel.downlevel("import fs from 'fs';")
        assertTrue(jsResult.warnings().any { it.contains("import") })
    }
}
