# Java 重构进度与兼容边界

本次在原仓库内渐进迁移，不另起一个缺少 QQ、Agent 或服务端功能的演示项目。原有 Gradle 多模块工程、配置格式、插件入口和打包规则继续使用；**当前不是纯 Java 项目**，也不能在不迁移其余模块前删除 Kotlin 编译器和运行库。

## 已迁移的 Java 业务逻辑

| 模块 | 迁移内容 | 兼容方式 |
| --- | --- | --- |
| `common/Bot` | `Cancelable`、`HExecution`、`CommandProvider`、`ChatLogHandler`、`ChatLogReply` 接口，以及仅屏蔽 QQ SDK 控制台输出的安装/卸载实现 | 相同包名、类名与 JVM 方法签名（内部输出过滤器为静态 Java 类），迁至 `src/main/java` |
| `common/Bot` | Agent 的有界算术解析、日志密钥遮盖、敏感词审核与可选 AI 二审 | Java 核心实现；保留同名 Kotlin `object` 与审核结果数据类入口 |
| `common/Bot` | 权限组/定时任务所用受限 YAML 解析和写入 | Java 核心实现；保留 `SimpleYaml` 的默认参数、方法与 `INSTANCE` |
| `common/Bot` | 版本比较、GitHub 更新地址验证与候选路由 | Java 核心实现；保留 Kotlin 调用方式与现有 Java 调用的 `INSTANCE` |
| `common/Bot` | 群名/QQ 昵称缓存、最近群聊、QQ 被动回复限额与旧版数据目录安全迁移 | Java 核心实现；保留 Kotlin 入口、`Pair`/`Entry` 返回类型、默认参数、迁移回调与旧数据格式 |
| `server/AdapterCommon` | 多平台 YAML 配置读取、默认值、重载和自定义命令解析 | Java 核心实现；保留 `YamlConfig` 的 Kotlin 构造器和公开 getter |
| `server/AdapterCommon` | QQ SDK 消息转换与命令快照的业务实现 | Java 核心实现；保留扩展函数供 Kotlin 调用 |
| `server/Spigot` | 安装插件 JAR 的匹配与歧义判定、子服与代理的聊天桥 | Java 核心实现；保留原 `ReleaseFiles`、`ProxyBridge` 入口和 Folia 调度语义 |
| `server/Proxy` | Bungee/Velocity 定时任务取消适配器、Velocity 宿主 Component 反射文本桥、Redis 命令路由解析及 WebPanel 代理命令 | 直接替换原 Kotlin 实现；保留任务构造器、`ParsedCommand` 数据类的 JVM 方法、`CommandUtils.INSTANCE` 与宿主 API 反射语义 |

> 注意：每项以实际源码和测试为准；完整 Kotlin 源迁移、插件生命周期和服务端真机验证尚未完成。

## 构建和测试

从项目根目录执行：

```bash
./gradlew build --no-daemon --console=plain
```

该命令包括各模块测试、Spigot/Proxy/Bootstrap 打包及打包后 JavaScript 引擎验证；CI 也不再跳过单元测试。另已在本机 Paper 1.21.11-132 使用**一次性测试密钥**预置签名缓存，确认轻量引导器在离线模式下动态启用完整插件、初始化 SQLite/WebUI 并正常关服；这不代表生产公钥已签过正式发布文件，也未验证线上下载、Folia、QQ 实际登录、群消息或管理员审批。构建依赖 QQ SDK 子模块，见 README 的镜像克隆说明。

轻量引导器、镜像目录、贡献者节点的安全协议与部署边界详见 [安全引导器说明](secure-bootstrap.md)。当前生产发布仍需用户使用其离线私钥签名清单并配置公开域名；不要把测试用密钥/JAR 交付生产服。

## 数据与输入安全回归

- 受限 YAML 的字符串 `null`、`~`、`[]`、`{}` 和嵌套列表/映射现在可以正确写回读回；平台配置与代理端 WebPanel 下载的 YAML 均限制长度、别名及嵌套深度，并禁止自定义 Java 类型标签。
- QQ 昵称/OpenID 拒绝换行、制表符等会污染 `nicknames.dat` 的控制字符；同一 OpenID 改名或昵称改绑时清理旧索引。
- SDK 图片/语音附件 MIME 或 ASR 字段缺失时，消息快照仍能生成，不再因 SDK `toString0()` 的空值访问中断。
- 数据迁移不再整体移动包含符号链接的目录；重复目录、SQLite 数据库/WAL 冲突保持不覆盖。

## 为何保留 Kotlin 桥接

- Kotlin `object` 在 JVM 上导出 `INSTANCE`；直接改为 Java 静态工具类会破坏脚本扩展和既有字节码调用。
- `YamlConfig` 的 Kotlin 构造器与 `MsgPack` 的数据类语义、扩展函数都是已存在的调用边界，先只替换内部业务实现。
- 直接把 interface 改为 Java 会失去 Kotlin Metadata；其字节码签名未变，但下游 Kotlin 代码若对这些接口方法使用命名实参，应改为位置参数。
- 旧数据（`data/`、权限组、定时任务、SQLite）不得在重构过程中丢失或覆盖；WebUI、QQ 和代理端的运行行为不可用新的简化 stub 冒充。
- **已知的原有安全边界**：`proxy-bridge.enabled` 默认关闭。当前 `huhobot:bridge` 入站插件消息没有代理身份认证，客户端可能伪造跨服聊天广播；在补齐双方签名/重放保护前，不要在允许不可信玩家加入的服务器启用它。本次 Java 迁移保留了协议，尚未把它当作已修复功能。

## 后续纯 Java 迁移范围

克隆时根工程包含 179 个一方生产 Kotlin 文件；当前仍有 **170 个**（Bot 93、AdapterCommon 3、Spigot 62、Proxy 12），另有原项目约 37 个 Kotlin 测试文件及新增测试；`server/Allay` 与 `server/Nukkit` 不在根构建中。后续应按依赖方向继续迁移状态存储/命令和 AI Agent 核心、WebUI、Spigot/Proxy 的真实插件入口及事件调度，逐步迁移测试。全部 Java 代码与对应行为测试、打包元数据和线上联调通过后，才能考虑移除 Kotlin Gradle 插件；OkHttp 等依赖也可能继续携带 Kotlin 运行库。
