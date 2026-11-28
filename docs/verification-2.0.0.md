# 2.0.0 验证摘要

版本 1.24 → 2.0.0，主包与代理端产物同版本发布。

- 本轮组件/回归测试：93 项通过，无失败、错误或跳过（`gradle :server-Spigot:test`，JDK 24 / Gradle 9.6.1）。其中 `ReloadGateTest` 4 项覆盖“保存后必须等到新快照生效”的时序。
- 打包 JavaScript 回调烟测通过（`PACKAGED_JAVASCRIPT_CALLBACK_OK`）。
- 主包含 `cn/huohuas001/*` 条目 0 个（历史包名已彻底清除），`agent/spigot/*` 172 个，`agent/velocity/*` 11 个，`agent/bungee/*` 10 个。
- 主包内 `velocity-plugin.json`（`id: huhobot`，`main: agent.velocity.HuHoBotVelocity`）与 `bungee.yml`（`main: agent.bungee.HuHoBotBungee`）均已展开为 `2.0.0`。
- `plugin.yml`：`version: '2.0.0'`、`api-version: '1.18'`、`folia-supported: true`。
- 已移除 `addon/` 目录下的 1.23.0 引擎构建残留（GraalJS / GraalPy，共约 158.8 MB）；脚本引擎自 v1.24 起随主包内嵌（Rhino 1.9.1 / LuaJ 3.0.1）。

修复项：网页配置 UI 首次点击「保存更改」静默失效（保存接口在重载完成前就回了 200，页面重读到的仍是旧快照）。现在 `applyWebUiConfigChanges` 对非主线程调用方（WebUI HTTP 线程、扫码登录线程）会等待包含本次改动的重载轮次真正 `activateReload()` 之后才返回，失败时回 500 并保留原配置；`ReloadGate` 用轮次计数区分“改动之前的旧轮次”和“改动之后的新轮次”，主线程调用方仍走立即返回的快路径。

主包 37466534 bytes，SHA-256：`1dd2e9b565032f5fbbbde76f7357030dac876e560cf587f9736fd884a420f54f`。

独立代理端产物 19576030 bytes（18.67 MB），SHA-256：`fc7b7c06e4a1d122360288dfbc935feeecb53aa3591bb61b9c640023d78126b0`。其 `kotlinx.coroutines` / `redis.clients.jedis` / `org.apache.commons.pool2` 已重定位到 `cn.huohuas001.huhobotPenguin.libs.*`；主包内嵌的代理端代码使用裸包名，两者都能在代理端运行。

未覆盖生产 QQ 公网投递及 Windows/macOS 实机；可信宿主扩展并非安全沙箱。
