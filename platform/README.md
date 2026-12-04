# HuHoBot Penguin 多平台原生适配器

每个服务端平台一个独立目录，互不依赖、互不干扰。全部复用 `common-Bot`
（平台无关核心：QQ 客户端、AI Agent、WebUI、存储、远程管理、分支迁移），
适配层只实现平台原语（日志 / 配置 / 调度 / 命令执行 / 事件桥接）。

| 目录 | 平台 | 覆盖版本 | 构建 |
|---|---|---|---|
| `Nukkit/` | Nukkit / PowerNukkitX | PNX（plugin.yml api 3.0~3.1） | 主 Gradle：`./gradlew :platform-Nukkit:shadowJar` |
| `Allay/` | Allay | 0.15.0 | 主 Gradle：`./gradlew :platform-Allay:shadowJar` |
| `Fabric/` | Fabric | 1.19.4 ~ 1.21.8（yarn 矩阵）；26.x（mojmap 反射版，规划中） | 独立 Loom：见下 |
| `Forge/` | Forge | 1.20.1 ~ 1.21.8（Forge 47~58，反射跨版本） | `build.sh` 或矩阵脚本 |

版本显示约定：`核心 2.2.0（仓库）· 适配 1.0.0（服务端）`，`/huhobot status` 同时显示两者。

## 构建（后来人员指南）

### 前置
- JDK 17（编译）；JDK 21+（运行建议）
- 网络：Fabric 矩阵需访问 maven.fabricmc.net / piston-meta.mojang.com；
  Forge 矩阵需访问 maven.minecraftforge.net

### Spigot / Nukkit / Allay（主 Gradle 统一构建）
```bash
cd repo
./gradlew :server-Spigot:shadowJar        # 主插件
./gradlew :platform-Nukkit:shadowJar      # Nukkit 原生
./gradlew :platform-Allay:shadowJar       # Allay 原生
```

### Fabric（独立 Loom 构建）
```bash
cd platform/Fabric
export JAVA_HOME=/path/to/jdk21
gradle build                              # 单版本（build.gradle.kts 内 mc/yarn/api 可改）
./build-matrix.sh                          # 矩阵：1.19.4~1.21.8 全部版本
# 产物：build/matrix/HuHoBot-Penguin-Fabric-<mc>-1.0.0.jar（已合并 common-Bot 运行时）
```

### Forge
```bash
cd platform/Forge
export JAVA_HOME=/path/to/jdk21
./build.sh                                 # 单版本（1.21.1，反射跨版本）
./build-matrix.sh                          # 矩阵：1.20.1~1.21.8
# 依赖三件套：libs/（forge-universal / eventbus / fmlcore / javafmllanguage）
# 其它 Forge 版本：将对应版本三件套放入 deps/<forge版本>/ 后跑矩阵脚本
```

## 运行措施

- Nukkit / Forge 端 JVM 建议附带 `--add-opens java.base/java.lang=ALL-UNNAMED`
  （PNX 事件执行器与 Forge 反射需要；缺省时插件仍可启动，事件监听降级）。
- 各端配置文件与 Spigot 版同构（config.yml 全字段），跨平台迁移直接复制即可；
  另有分支迁移系统：其它发行版/分支的 jar 直接替换时自动识别来源并迁移。

## 三类审查（提交前必须）

1. 语言审查：UI 文案 / 注释 / 提交信息无不当用语。
2. 安全审查：无硬编码密钥；无用户输入驱动的反射/命令执行；桥远程指令有鉴权+长度+换行+截断四重防护。
3. 隐私审查：无用户数据收集上报；日志经 LogSafety.clean 脱敏；管理凭据仅本地生成。

## 新增平台指南

1. 建 `platform/<平台>/`，实现 `agent.HuHoBot` 接口（必需成员：
   getBotAppId / getBotSecret / createCommandExecutor / reloadPluginConfig / getOnlineList
   / broadcastMessage / getChatFormat / getMotd / getBotName / getPlatform / getPluginVersion
   / log_* / submit*）。
2. 配置：继承 `agent.config.AgentConfigReader`，实现基础读取层（raw 系 + ai 系），
   即获得全部 231 项配置语义。
3. `onEnable` 顺序：configManager.initialize → BranchMigration.run → initializeRuntime → 事件注册。
4. `onDisable`：stopBridgeServer + shutdownRuntime。
