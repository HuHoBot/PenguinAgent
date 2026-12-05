# 安全轻量引导器（实验性：禁止直接部署到生产服）

## 体积调查

现有全平台 JAR 约 35.8 MiB，ZIP 条目压缩体积中：`fonts/` 6.25 MiB、BouncyCastle 5.05 MiB、SQLite（含多个平台本地库）约 2.98 MiB、`inventory/` 2.50 MiB、fastjson 约 2.18 MiB、Rhino 1.41 MiB、Kotlin 标准库 1.60 MiB、协程 1.30 MiB、`online/` 1.05 MiB。它们不能简单从现有插件入口移除：`HuHoBotSpigot` 直接继承 Bukkit `JavaPlugin` 并加载 QQ/配置等代码。BouncyCastle 的 PQC 类不能盲目裁剪，旧环境实际有初始化失败的记录。

新增 `:server-Bootstrap` 是独立 Java 17 引导插件；目标只是 **减小初始下载的引导 JAR**，首次下载的已签名完整运行时仍是大 JAR，并不会减少游戏服务器最终磁盘/内存占用。通过平台自己的 `PluginManager.loadPlugin` 请求加载经过验证的完整插件，而不是不受支持地修改宿主类加载器或自行构造 `JavaPlugin`。这条路径已在隔离的 Paper 1.21.11-132/Java 25 服务器用**一次性测试签名及预置缓存**验证：完整插件初始化 SQLite、WebUI，并能正常关服；尚未测试在线镜像下载、Folia 或正式发行密钥，因此**不可宣称生产发布已经就绪**。Proxy/Bungee/Velocity 的轻量入口仍未实现，继续使用现有独立或多端完整版 JAR。

## 离线密钥和清单（绝不要在文件服务器/Worker/仓库保存私钥）

用户已提供 X.509 DER 格式的 Ed25519 **公钥**，构建默认将其写进引导 JAR，密钥身份 `release-1`。私钥由用户自行离线保管，**不得**交给 CI、Worker、志愿者或仓库；只有持有对应私钥者才能签署可执行文件的哈希。构建时可用 `-PpenguinReleasePublicKey=<Base64>` 和 `-PpenguinReleaseKeyId=release-1` 显式覆盖（换钥需重新向用户确认和发布引导 JAR）。缺失/损坏的公钥会使插件拒绝所有下载和执行；修改本地 `config.yml`、Worker 或镜像返回的清单，不得更换内置公钥。以下是用户**自行离线**生成密钥的参考命令，请勿在联网构建机或本项目目录保存私钥：

```sh
umask 077
openssl genpkey -algorithm Ed25519 -outform DER -out release.pk8
openssl pkey -inform DER -in release.pk8 -pubout -outform DER | base64 -w0
```

签名工具读取私钥文件，不把它包含在 JAR/镜像或 Docker 中：

```sh
java -cp build/gather-jar/HuHoBot-Penguin-Bootstrap-2.1.0.jar \
  agent.bootstrap.ReleaseManifestTool sign /offline/release.pk8 \
  build/gather-jar/HuHoBot-Penguin-2.1.0.jar 2.1.0 1 release-1 manifest.v1
java -cp build/gather-jar/HuHoBot-Penguin-Bootstrap-2.1.0.jar \
  agent.bootstrap.ReleaseManifestTool verify manifest.v1 \
  build/gather-jar/HuHoBot-Penguin-2.1.0.jar
```

**先上传完整 JAR 并校验来源，再发布签名清单**。发行服务需要将清单托管在配置的 `https://git.summersun.top/.../manifest.v1` 稳定地址；当前镜像仓库未提供此文件，文档地址只是模板。Cloudflare Worker/D1 已部署到用户账户，绑定用户域名 `https://mc.api.summersun.top/v1/discovery`（备用 `workers.dev` 站点）；发现目录初始为空。用户域名的 DNS、Cloudflare TLS 证书和 `/v1/discovery` 均已从测试主机验证，默认引导器 `discovery-url` 已配置为此地址；目录初始为空 `{"schema":1,"mirrors":[]}`，未授权管理员请求为 401、公开注册为 404。当前测试主机对 `workers.dev` 的 DNS 有异常，不使用它替代自定义域名。签名内容的严格 ASCII 字段按顺序排列：产品、频道、递增 sequence、签发/过期 Unix 秒、版本/GitHub tag、一个或多个 `asset=平台|安全文件名|字节数|sha256`。封套为 `PENGUIN-ENVELOPE/1`、`kid`、规范 Base64URL payload 和 Ed25519 signature；验签覆盖域隔离前缀与**原始 payload 字节**，绝不先信任镜像发来的 SHA。测试时间范围最多七天；断网重启只使用此前签名并在本机接受过、且启动时重新哈希通过的旧运行时。需要离线升级时由运营者手动导入签名清单和文件，不能以 unsigned 404 或镜像指令降级。

## 网络、镜像与缓存

- 固定地址从自定义 `manifest-url`（建议 `git.summersun.top`）取得**签名**文件列表；Worker/Pages 的 `/v1/discovery` 只返回人工批准的 URL 提示，不是哈希/版本/公钥的来源。
- 本机拥有的文件服务器优先于志愿者服务器；再依次是第三方 GitHub 镜像、CF GitHub 加速、GitHub 原站。每个等级内按 HEAD 延迟排序；最多尝试 8 个自有节点、4 个发现节点和 4 个自定义 GitHub 镜像，单源最多 45 秒、整次文件下载最多 2 分钟，防止恶意目录无限拖延；失败/哈希不符会尝试下一源，但任何源都不能改变已验签的哈希。
- 付费/志愿者节点提供 `GET /v1/blobs/sha256/<64位哈希>` 和 `/healthz`；节点代码、静态 Go 二进制、非 root 只读 Docker 模板见 `dist/blob-node/`。Cloudflare Worker + D1 的管理员审核/撤销模板见 `dist/discovery-worker/`。没有公开自助上传或自助批准，管理员必须线下核实贡献者控制权。
- 引导器在工作线程将下载流限长写入随机临时文件，计算 SHA-256 后原子搬移并再次验证；每次启动也复验缓存。签名、缓存状态、HTTPS/TLS 主机名、DNS 结果或 JAR 描述不符合要求时拒绝加载。日志不能把哈希来自下载服务器的未签名文本当作可信数据。
- `dns.mode=system` 使用系统解析但逐连接拒绝私有/保留 IP，TLS + 离线签名仍保护代码真实性；`dns.mode=doh` 可使用自定义 HTTPS DoH URL 与其引导 IP，默认示例为 Google DNS `8.8.8.8/8.8.4.4`。114.114.114.114 仅提供普通明文 DNS，并不解决 DNS 投毒；如使用其服务，必须指定运营方真实 HTTPS DoH 域名和可验证的 TLS 证书/引导 IP，不能把 UDP DNS 包装成安全 DoH。专用下载客户端不使用 JVM 系统代理，避免代理绕开已校验 DNS；DoH 保证可用性和解析路径，**不替代 TLS 与签名**。
- 本地 DNS/文件系统管理员或线下签名私钥本身被攻破，镜像选择及 SHA-256 无法补救；请保护缓存目录权限、私钥、域名和时间源。运行库载入仍需完整服务器联调（Paper/Folia、QQ、SQLite 原生库、WebUI、代理）。

## 本地验收（2026-12-05）

- 完整版 Spigot JAR：**37,530,853 B（35.79 MiB）**；Java-only 引导 JAR：**1,236,163 B（1.18 MiB）**，初始文件约缩小 **96.7%**。运行后仍需缓存并载入完整 JAR。
- `./gradlew build --no-daemon --console=plain` 全模块 **215 项测试通过**；签名篡改/错误密钥、过期/回滚、缓存污染、YAML 入口歧义、内网/保留 DNS、镜像优先级均有单测。
- 经用户同意，在隔离的 Paper 1.21.11-132、Java 25、仅本机监听的测试服，使用一次性**测试**私钥签署并预置完整 JAR：插件列表显示引导器和正式插件两者均启用；SQLite、WebUI、字体正常初始化；`stop` 命令正常退出，状态 0。未使用用户正式私钥，也未对公网镜像下载做端到端测试。
- 志愿节点 `go test -race ./...`、`go vet ./...`、Docker 镜像构建及容器内 GET/HEAD 实测通过；Cloudflare Worker/Pages D1 SQLite 仿真 **9 项测试通过**（含真实 Worker 第三参数 `ExecutionContext` 回归测试，已修复初次线上 503）。Worker 和 D1 已在用户账户实际部署，D1 表和管理员密钥绑定经 Cloudflare 控制面确认；用户自有域名已绑定，TLS/发现目录及认证边界已经过线上 HTTP 测试；**真实志愿/自有镜像节点和正式签名发布清单仍未上线**，不能把目录空响应当作完整运行库可下载。

## 当前安全边界

旧版 `MEU.json` 强制 OTA 的哈希取自同一个**未签名**清单，镜像可同时替换清单和 JAR，因此本次先停用其自动启动；后续只能让签名发布策略恢复它。`build/gather-jar/` 的原完整版 JAR 保留用于实际部署/回退。Paper 离线预置缓存热加载成功不等于真实公网下载、Folia 或 QQ 授权成功；在**对应用户公钥的正式签名清单**、文件服务器地址、源站文件及端到端联调都齐备之前，不要替换生产服原始插件。
