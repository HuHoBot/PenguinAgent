package agent.web

import com.alibaba.fastjson.JSON

/**
 * WebUI 配置表单的字段定义。
 *
 * @property path    配置键的 dotted path（如 "bot.app-id"）
 * @property label   前端展示的中文标签
 * @property type    控件类型：text / password / number / boolean / select / list / textarea / command-map / object-list
 * @property description 字段说明（前端灰字提示）
 * @property options select 类型的可选项
 * @property placeholder 输入框占位提示
 * @property fields  object-list 类型的子字段定义
 */
data class FieldSpec(
    val path: String,
    val label: String,
    val type: String,
    val description: String = "",
    val options: List<String> = emptyList(),
    val placeholder: String = "",
    val fields: List<FieldSpec> = emptyList()
)

/**
 * WebUI 配置表单的分节定义。
 *
 * @property description 分节介绍，手写在这里；不要自动拼接字段说明
 */
data class SectionSpec(
    val key: String,
    val title: String,
    val description: String = "",
    val fields: List<FieldSpec>
)

/** 生成前端所需的完整配置表单 schema。 */
object WebUiSchema {

    private val BOT_SECTION = SectionSpec(
        key = "bot",
        title = "QQ 机器人",
        description = "机器人的身份凭据与工作范围。首次部署可先留空，启动后用控制台或 WebUI 扫码自动填入 AppID 与 Secret。" +
            "群列表留空表示不限制；开启自动收录后，陌生群里的消息会把该群 OpenID 记进来。",
        fields = listOf(
            FieldSpec("bot.app-id", "AppID", "text", "QQ 开放平台机器人 AppID", placeholder = "102123456"),
            FieldSpec("bot.secret", "Secret", "password", "QQ 开放平台机器人密钥"),
            FieldSpec("bot.name", "机器人名称", "text", "机器人显示的昵称"),
            FieldSpec("bot.groups", "群列表", "list", "允许机器人工作的群 OpenID（每行一个）"),
            FieldSpec("bot.suppress-console-output", "屏蔽 SDK 控制台输出", "boolean", "关闭 QQ Bot SDK 直接写入 System.out 的调试输出"),
            FieldSpec("bot.auto-add-groups", "自动收录陌生群", "boolean", "收到未配置群的 QQ 消息时，自动把群 OpenID 写入群列表"),
            FieldSpec("compatibility.server-mode", "调度兼容模式", "select", "auto 按运行期自动判断；hybrid 仅用于同时支持两种调度的杂交端", options = listOf("auto", "paper", "folia", "hybrid")),
            FieldSpec("chat-log.enabled", "聊天记录图片", "boolean", "启用 /聊天记录 与 /玩家聊天；仅内存保留，不写入磁盘"),
            FieldSpec("chat-log.page-size", "每页行数", "number", "超长消息占两行，实际条数会减少"),
            FieldSpec("chat-log.max-length", "单条最大字符", "number", "超出部分在图片中省略"),
            FieldSpec("chat-log.keep", "内存保留条数", "number", "30-5000"),
            FieldSpec("chat-log.cooldown-seconds", "查询冷却秒数", "number", "同一群两次查询的最短间隔"),
            FieldSpec("message.send-policy", "消息发送策略", "select", "auto 优先被动回复，额度耗尽才主动；active 始终主动", options = listOf("auto", "active")),
            FieldSpec("message.passive-reply.enhanced-groups", "已确认50次额度的群", "list", "仅填机器人开发者在群内为群主/管理员的群OpenID；不是机器人账号的角色。未列出为5次，平台最终核验。")
        )
    )

    private val UPDATE_CHECK_SECTION = SectionSpec(
        key = "update-check",
        title = "版本更新",
        description = "启动时后台检查一次新版，/版本 命令会再检查一次。只认 GitHub 正式 Release，Pre-Release 不计入。",
        fields = listOf(
            FieldSpec("update-check.enabled", "检查新版本", "boolean", "启动时后台检查一次，/版本 命令会再检查一次；只认 GitHub 正式 Release"),
            FieldSpec("update-check.url", "自定义数据源", "text", "逗号分隔的 URL，可返回纯文本版本号或 JSON；留空使用内置数据源")
        )
    )

    private val PLACEHOLDER_API_SECTION = SectionSpec(
        key = "placeholder-api",
        title = "PlaceholderAPI",
        description = "装了就生效，没装也不影响。开启后配置里的 %占位符% 交给 PlaceholderAPI 解析，未安装时原样保留。",
        fields = listOf(
            FieldSpec("placeholder-api.enabled", "启用占位符解析", "boolean", "安装 PlaceholderAPI 后，配置中的 %占位符% 交由它解析；未安装时原样保留")
        )
    )

    private val SERVER_SECTION = SectionSpec(
        key = "server",
        title = "服务器",
        description = "与本服务器身份相关的设置。服务器名称会出现在进服、退服、死亡等播报里；WebUI 端口与管理密码只在本机生效，修改后需重启。",
        fields = listOf(
            FieldSpec("serverName", "服务器名称", "text", "查在线图片和游戏提示中的名称，支持 MiniMessage、§ 与 & 颜色码"),
            FieldSpec("webui-port", "WebUI 端口", "number", "WebUI 管理界面端口，修改后需重启生效"),
            FieldSpec("command-sender", "命令执行器", "select", "Hybrid=混合控制台；其他=模拟控制台", options = listOf("Hybrid", "Console"))
        )
    )

    private val CHAT_FORMAT_SECTION = SectionSpec(
        key = "chat-format",
        title = "聊天格式",
        description = "控制游戏与 QQ 群之间的聊天互通。触发前缀是常用手段：填 # 后只有以 # 开头的游戏消息才会被转发，可避免刷屏。",
        fields = listOf(
            FieldSpec("chat-format.from-game", "游戏→群 格式", "text", "占位符：{name} {message}", placeholder = "[游戏] {message}"),
            FieldSpec("chat-format.from-group", "群→游戏 格式", "text", "占位符：{name} {message}；支持 MiniMessage（<gold>、<#FFAA00>）与 & 颜色码", placeholder = "[QQ] {name}: {message}"),
            FieldSpec("chat-format.post-chat", "转发游戏聊天", "boolean", "是否把游戏聊天转发到群"),
            FieldSpec("chat-format.strip-colour-codes", "去掉颜色码", "boolean", "QQ Markdown 不支持颜色；转发前去掉 §/& 代码"),
            FieldSpec("chat-format.start-with", "触发前缀", "text", "游戏消息必须以此前缀开头才转发；留空转发全部")
        )
    )

    private val PLAYER_EVENTS_SECTION = SectionSpec(
        key = "player-events",
        title = "玩家事件",
        description = "玩家进服、退服、死亡时自动发到 QQ 群的通知。死亡播报里的 {message} 是自动生成的中文死亡描述，" +
            "例如「Steve 被苦力怕杀死了」「Steve 从高处摔落而死」，不是游戏原版的英文。",
        fields = listOf(
            FieldSpec("player-events.join.enabled", "进服通知", "boolean", "玩家进服时在群内发送通知"),
            FieldSpec("player-events.join.format", "进服格式", "text", "占位符：{name}", placeholder = "[游戏] {name} 加入了服务器"),
            FieldSpec("player-events.quit.enabled", "退服通知", "boolean", "玩家退服时在群内发送通知"),
            FieldSpec("player-events.quit.format", "退服格式", "text", "占位符：{name}", placeholder = "[游戏] {name} 离开了服务器"),
            FieldSpec("player-events.death.enabled", "死亡播报", "boolean", "玩家死亡时在群内播报死亡描述"),
            FieldSpec("player-events.death.format", "死亡播报格式", "text", "占位符：{name}、{message}（中文死亡描述）", placeholder = "[游戏] {name} {message}"),
            FieldSpec("player-events.death.use-plugin-message", "使用其它死亡信息插件文本", "boolean", "关闭时用内置的中文死亡描述；开启后读取其它死亡信息插件的原文")
        )
    )

    private val SERVER_NOTIFY_SECTION = SectionSpec(
        key = "server-notify",
        title = "服务器状态通知",
        description = "服务器关闭、重启完成、意外关闭时向 QQ 群发送提醒。关机通知在服务器停止的瞬间发送；" +
            "重启和意外关闭只能在下次启动时判断，因此会在机器人连上 QQ 后补发。" +
            "「重启判定窗口」设得太短会把重启较慢的服务器当成普通开机，从而漏发重启通知。",
        fields = listOf(
            FieldSpec("server-notify.enabled", "总开关", "boolean", "关闭后关机、重启、意外关闭通知都不发送"),
            FieldSpec("server-notify.shutdown.enabled", "关机通知", "boolean", "服务器正常关闭时立即发送"),
            FieldSpec("server-notify.shutdown.message", "关机消息", "text", "可用占位符：{server}、{platform}", placeholder = "服务器已正常关闭"),
            FieldSpec("server-notify.restart.enabled", "重启通知", "boolean", "服务器在判定窗口内重新启动时发送"),
            FieldSpec("server-notify.restart.message", "重启消息", "text", "可用占位符：{server}、{platform}", placeholder = "服务器已重启完成"),
            FieldSpec("server-notify.crash.enabled", "意外关闭通知", "boolean", "上次运行未正常关闭时，下次启动并连上 QQ 后发送"),
            FieldSpec("server-notify.crash.message", "意外关闭消息", "text", "可用占位符：{server}、{platform}", placeholder = "服务器意外关闭（崩溃或被强制结束），请管理员检查控制台"),
            FieldSpec("server-notify.restart-window", "重启判定窗口（秒）", "number", "上次正常关闭后多少秒内重新启动算作重启，建议 120-300"),
            FieldSpec("server-notify.performance.enabled", "性能异常预警", "boolean", "持续低 TPS 或高内存占用时发预警，恢复后再通知"),
            FieldSpec("server-notify.performance.tps-threshold", "TPS 阈值", "number", "连续低于此值时判定为性能异常"),
            FieldSpec("server-notify.performance.memory-threshold", "内存阈值", "number", "已用堆内存占最大堆的比例，0–1，如 0.9")
        )
    )

    private val MARKDOWN_SECTION = SectionSpec(
        key = "markdown",
        title = "Markdown",
        description = "查在线等命令使用的卡片模板，放在插件 data/Markdown 文件夹里，可自行编辑排版与图片。",
        fields = listOf(
            FieldSpec("markdown.queryOnline", "在线查询模板", "text", "Markdown 目录下的模板文件名", placeholder = "online.md")
        )
    )

    private val MOTD_SECTION = SectionSpec(
        key = "motd",
        title = "MOTD",
        description = "群里查本服务器信息时返回的内容。IP 与端口用于实际探测在线状态，可留空只展示文本。",
        fields = listOf(
            FieldSpec("motd.server-ip", "服务器 IP", "text", "用于 MOTD 查询显示的服务器地址", placeholder = "127.0.0.1"),
            FieldSpec("motd.server-port", "服务器端口", "number", "用于 MOTD 查询的端口"),
            FieldSpec("motd.api", "MOTD API 地址", "text", "可选：自定义 MOTD 查询接口"),
            FieldSpec("motd.text", "MOTD 文本", "textarea", "默认展示的 MOTD 内容"),
            FieldSpec("motd.post-img", "发送图片", "boolean", "MOTD 结果附带图片"),
            FieldSpec("motd.use-markdown", "使用 Markdown", "boolean", "MOTD 结果使用 Markdown 卡片")
        )
    )

    private val WHITELIST_SECTION = SectionSpec(
        key = "whitelist",
        title = "白名单命令",
        description = "绑定成功与解绑时自动执行的服务器命令。绑定后自动加白、解绑后自动移出；开启强制绑定时这两条不再执行。",
        fields = listOf(
            FieldSpec("whitelist.add-command", "添加命令", "text", "占位符：{name}", placeholder = "whitelist add {name}"),
            FieldSpec("whitelist.del-command", "删除命令", "text", "占位符：{name}", placeholder = "whitelist remove {name}")
        )
    )

    private val FILTER_SECTION = SectionSpec(
        key = "filter-regex",
        title = "正则过滤",
        description = "命中正则的片段会被替换成 *，适合屏蔽脏话、广告或不想同步的内容（每行一条正则）。",
        fields = listOf(
            FieldSpec("filter-regex", "过滤正则列表", "list", "命中这些正则的消息会被替换为 *（每行一条）")
        )
    )

    private val ADMIN_SECTION = SectionSpec(
        key = "admin",
        title = "管理员",
        description = "谁能用加管理、执行命令等敏感指令。群主与群管理天然有权限，也可以在这里手动追加管理员 OpenID。",
        fields = listOf(
            FieldSpec("admin.mode", "管理员模式", "select", "qq=仅群主/群管理；config=仅配置文件指定；both=两者皆可", options = listOf("both", "qq", "config")),
            FieldSpec("admin.openids", "管理员 OpenID", "list", "配置文件指定的管理员 OpenID（每行一个）")
        )
    )

    private val FEATURES_SECTION = SectionSpec(
        key = "features",
        title = "功能",
        description = "整体功能开关。全量转发默认开启，关闭后只处理与本机器人直接相关的消息。",
        fields = listOf(
            FieldSpec("features.full-amount", "全量转发", "boolean", "默认全量处理所有消息")
        )
    )

    private val AUDIT_SECTION = SectionSpec(
        key = "audit",
        title = "内容审核",
        description = "转发前的内容审核。填入 OpenAI 兼容接口后会先做本地敏感词检测、再送审；留空则只做本地检测。",
        fields = listOf(
            FieldSpec("audit.base-url", "审核接口地址", "text", "OpenAI 兼容审核服务地址；留空仅本地敏感词首检"),
            FieldSpec("audit.api-key", "审核 API Key", "password", "审核服务密钥"),
            FieldSpec("audit.model", "审核模型", "text", "审核使用的模型名", placeholder = "gpt-4o-mini"),
            FieldSpec("moderation.sensitive-words.ai-review", "AI 二次审核", "boolean", "先用本地词表，再让审核模型判断；网络失败不单独拦截"),
            FieldSpec("moderation.sensitive-words.auto-recall", "违规消息自动撤回", "boolean", "尝试撤回违规入站消息；需群管理权限且受平台两分钟时限限制"),
            FieldSpec("moderation.sensitive-words.allow-none", "完全无内置词表", "boolean", "默认关闭；打开后仅使用自定义词表，不能绕过平台审核或权限，风险由服主承担"),
            FieldSpec("moderation.sensitive-words.notify-user", "命中后提示用户", "boolean", "默认关闭=只静默撤回；开启后撤回并 @ 提醒触发者"),
            FieldSpec("moderation.blacklist", "QQ 成员黑名单", "list", "黑名单成员的 QQ OpenID（每行一个）；这是群成员黑名单，不是违禁词表"),
            FieldSpec("moderation.block-messages", "忽略黑名单消息", "boolean", "直接忽略黑名单用户的消息，不转发也不触发命令")
        )
    )

    private val AGENT_SECTION = SectionSpec(
        key = "agent",
        title = "AI Agent",
        description = "让群友用自然语言指挥服务器（/agent）。可查插件、执行命令等；命令执行建议保持手动审批，避免误操作。",
        fields = listOf(
            FieldSpec("agent.enabled", "启用 Agent", "boolean", "关闭后 /agent 命令不可用"),
            FieldSpec("agent.base-url", "接口地址", "text", "OpenAI 兼容接口地址"),
            FieldSpec("agent.api-key", "接口密钥", "password", "AI 接口密钥"),
            FieldSpec("agent.model", "模型名", "text", "使用的模型", placeholder = "gpt-4o-mini"),
            FieldSpec("agent.max-steps", "每次任务最大步数", "number", "1..100；默认15，审批或休眠后继续累计"),
            FieldSpec("agent.max-wait-seconds", "单次等待上限秒数", "number", "1..86400；默认300，7200可等待两小时；不阻塞tick，重启不恢复"),
            FieldSpec("agent.max-tokens", "生成 token 上限", "number", "0 使用上游默认值"),
            FieldSpec("agent.timeout-seconds", "模型请求超时秒数", "number", "30..600，不是任务总时长"),
            FieldSpec("agent.system-prompt", "身份描述", "textarea", "留空用默认身份，当前服务器与工具权限规则仍会附加"),
            FieldSpec("agent.tools", "工具白名单", "list", "空列表允许全部工具；例如 calculate、random_choice、sleep、get_online_list"),
            FieldSpec("agent.command-mode", "命令执行模式", "select", "manual=手动审批；auto=自动执行", options = listOf("manual", "auto")),
            FieldSpec("agent.hide-fetch-results", "不在群聊输出获取类结果", "boolean", "开启后获取插件列表、命令帮助、服务器日志等结果只交给 AI，不在群里发卡片"),
        FieldSpec("agent.think", "深度思考", "boolean", "原生推理模型用：开启后才向接口附加思考参数，需同时配好推理设置与参数名；与思考引导互斥，开启思考引导后本项不生效"),
        FieldSpec("agent.think-visibility", "思考展示方式", "select", "思考过程往哪儿送：log=只写日志（默认）/ group=只发 QQ 群 / both=都发", options = listOf("log", "group", "both")),
        FieldSpec("agent.think-param", "思考参数名", "select", "按模型厂商选择传给接口的思考参数名", options = listOf("reasoning_effort", "effort", "thinking_level", "reasoning.effort", "thinking.type", "thinking_budget", "enable_thinking")),
        FieldSpec("agent.think-level", "推理设置", "text", "档位 none/minimal/low/medium/high/xhigh/max，也可填整数 token 预算或 true/false；留空不附加思考参数", placeholder = "medium"),
        FieldSpec("agent.think-guide", "思考引导", "boolean", "非推理模型用：追加提示词让模型用 [思考] 模拟深度思考；与深度思考互斥，开启后深度思考相关设置不生效"),
        FieldSpec("agent.think-guide-prompt", "思考引导提示词", "textarea", "留空则使用代码内置默认值"),
        FieldSpec("agent.context.compress.target", "压缩目标 token", "number", "上下文压缩后的目标 token 数，兼作压缩结果的校验上限"),
        FieldSpec("agent.context.compress.keep", "压缩保留条数", "number", "压缩时原样保留的最近消息条数"),
        FieldSpec("agent.context.compress.prompt", "压缩提示词", "textarea", "支持 {target} 占位符，留空则使用代码内置默认值"),
        FieldSpec("agent.context.truncate.drop", "默认删除条数", "number", "/删除信息 未指定条数时默认删除的条数"),
        FieldSpec("agent.memory.enabled", "长期记忆", "boolean", "AI 可把重要信息存入记忆文件，下次会话仍记得；按群隔离，纯 YAML 文件"),
        FieldSpec("agent.memory.max-items", "每群记忆上限", "number", "10–2000，超过后丢弃最旧的记忆")
        )
    )

    private val COMMANDS_SECTION = SectionSpec(
        key = "commands",
        title = "命令与 QQ 面板",
        description = "逐条控制命令是否可用、是否推送到 QQ 指令面板。面板最多 20 个位置，优先级数字越小越靠前。",
        fields = listOf(
            FieldSpec("command-panel.show-admin-commands", "管理员命令对所有人显示", "boolean", "只影响 QQ 面板可见性；执行管理员命令时仍严格验证权限"),
            FieldSpec("commands", "命令设置", "command-map", "启用控制能否执行；面板控制是否推送；优先级越小越先占用 20 个面板名额")
        )
    )

    private val CUSTOM_COMMANDS_SECTION = SectionSpec(
        key = "custom-commands",
        title = "自定义命令",
        description = "自己给机器人加指令：群友发送触发词，机器人代为执行对应的服务器命令。权限等级填 0 表示所有人可用。",
        fields = listOf(
            FieldSpec("custom-commands", "自定义命令列表", "object-list", "配置机器人自定的命令（key=触发词，command=执行的服务器命令，permission=所需权限等级）",
                fields = listOf(
                    FieldSpec("key", "触发词", "text"),
                    FieldSpec("command", "执行命令", "text"),
                    FieldSpec("permission", "权限等级", "number"),
                    FieldSpec("pushMenu", "推送面板", "boolean", "是否同步到 QQ 命令面板")
                )
            )
        )
    )

    private val BINDING_SECTION = SectionSpec(
        key = "binding",
        title = "绑定",
        description = "把 QQ 账号和 MC 玩家名关联起来，用于查背包与末影箱。绑定以 openid 为准，在一个群绑定后本服务器所有群都通用。" +
            "开启强制绑定后，未绑定玩家进服务器会被踢出并拿到验证码，须在 QQ 群执行 /绑定 <验证码> 才能进入；" +
            "启用强制绑定时不要再叠加白名单插件或 Minecraft 自带白名单。",
        fields = listOf(
            FieldSpec("binding.max-bindings", "最多绑定账号数", "number", "一个 QQ 号最多可绑定的游戏账号数量，默认 1；大于 1 时 /绑定 <游戏ID> 可继续绑定，/解除绑定 <游戏ID> 解除指定角色"),
            FieldSpec("binding.require-game-verification", "游戏内验证", "boolean", "绑定时是否需要游戏内 /qqbind 验证；关闭时直接绑定无需游戏内操作。强制绑定下被踢出的玩家用验证码直接绑定，但免验证玩家主动绑定时仍由本项决定"),
            FieldSpec("binding.force-bind", "强制绑定", "boolean", "未绑定的玩家进服务器会被踢出并拿到 5 位验证码，必须先在 QQ 群执行 /绑定 <验证码> 才能进入。若要开启，请勿再叠加白名单插件或 Minecraft 自带白名单"),
            FieldSpec("binding.force-bind-groups", "强制绑定 QQ 群号", "list", "强制绑定提示里展示的 QQ 群号，可填多个；留空则不提示具体群号"),
            FieldSpec("binding.verify-exempt", "免验证名单", "list", "这些玩家无需 QQ 绑定即可进入服务器，适用于受限于设备或环境无法使用 QQ 的人员，由管理员人工审查后添加（也可在 QQ 群用 /添加免验证 <玩家名>）"),
            FieldSpec("binding.member-check.enabled", "退群检查", "boolean", "定期检查绑定成员是否已退出配置群，退群后自动解绑"),
            FieldSpec("binding.member-check.interval-minutes", "检查间隔（分钟）", "number", "退群检查的轮询间隔"),
            FieldSpec("binding.member-check.notify-group", "退群通知", "boolean", "检测到成员退群时在群里通知"),
            FieldSpec("binding.card.enabled", "我的绑定卡片", "boolean", "群友发送「我的绑定」时返回头像+角色列表+在线状态的图片")
        )
    )

    private val COMMAND_BLACKLIST_SECTION = SectionSpec(
        key = "command-blacklist",
        title = "命令黑名单",
        description = "禁止通过 /执行 运行的服务器命令，名单内的命令群里任何人都触发不了（每行一个，如 op、deop）。",
        fields = listOf(
            FieldSpec("command-blacklist", "禁止执行的命令", "list", "禁止通过 /执行 运行的服务器命令（不区分大小写，每行一个，如 op、deop）。斜杠与 bukkit:/minecraft: 前缀会被自动忽略，平台支持时别名也会一并拦截")
        )
    )

    private val ONLINE_LIST_SECTION = SectionSpec(
        key = "online-list",
        title = "查在线图片",
        description = "查在线图片的布局、皮肤来源与名称样式。皮肤来源按顺序尝试，全部失败时用内置默认头像；离线服默认不外请求皮肤站。",
        fields = listOf(
            FieldSpec("online-list.enabled", "启用查在线", "boolean", "关闭后 /查在线 不再生成图片"),
            FieldSpec("online-list.title", "图片标题", "text", "支持 MiniMessage、§ 与 & 颜色码"),
            FieldSpec("online-list.page-size", "每页人数", "number", "超过时自动分页"),
            FieldSpec("online-list.max-render-players", "单图最多绘制人数", "number", "超出名单以文字补充"),
            FieldSpec("online-list.columns", "玩家列数", "number", "常用 1/2/3 列"),
            FieldSpec("online-list.cooldown-seconds", "查询冷却秒数", "number", "同一群两次查询的最短间隔"),
            FieldSpec("online-list.image-max-bytes", "单图最大字节", "number", "超过后自动压缩，默认 20971520"),
            FieldSpec("online-list.address", "连接地址", "text", "图片中展示的服务器地址；留空不展示，避免意外公开"),
            FieldSpec("online-list.footer-text", "底部文字", "text", "图片底部展示的文字"),
            FieldSpec("online-list.custom-lines", "自定义信息行", "list", "每行一条，支持 MiniMessage、§ 与 & 颜色码；空行不占空间"),
            FieldSpec("online-list.admin-permission", "管理员权限节点", "text", "留空时按 LuckPerms 组和 QQ 管理员自动判定"),
            FieldSpec("online-list.display.prefix", "显示称号前缀", "boolean", "在玩家名前显示前缀"),
            FieldSpec("online-list.display.suffix", "显示称号后缀", "boolean", "在玩家名后显示后缀"),
            FieldSpec("online-list.display.admin-groups", "管理员组名", "list", "LuckPerms 组名，组内玩家按管理员金边卡片显示"),
            FieldSpec("online-list.display.core-name", "核心别名", "text", "图片中显示的核心名称；留空自动探测"),
            FieldSpec("online-list.display.prefix-format", "前缀模板", "text", "可用 {name} {display} {world} {ping} {server} {online} {max} 与 %PlaceholderAPI%"),
            FieldSpec("online-list.display.suffix-format", "后缀模板", "text", "可用变量同上"),
            FieldSpec("online-list.skin.enabled", "加载网络皮肤", "boolean", "关闭后用内置默认头像"),
            FieldSpec("online-list.skin.offline-default-skins", "离线服只用内置皮肤", "boolean", "默认开启：离线服不请求皮肤站；装皮肤插件后仍显示其皮肤"),
            FieldSpec("online-list.skin.timeout-ms", "皮肤请求超时（毫秒）", "number", "单个皮肤源的超时时间，失败自动回退"),
            FieldSpec("online-list.skin.cache-size", "头像缓存容量", "number", "本地缓存的皮肤/头像数量"),
            FieldSpec("online-list.skin.download-threads", "下载并发数", "number", "调低可减少低配机器瞬时负载"),
            FieldSpec(
                "online-list.skin.sources", "皮肤来源", "object-list", "按顺序尝试，失败后继续下一项",
                fields = listOf(
                    FieldSpec("type", "来源类型", "select", "csl/mojang/ely/ashcon/crafatar/avatar", options = listOf("csl", "mojang", "ely", "ashcon", "crafatar", "avatar")),
                    FieldSpec("url", "查询 URL", "text", "支持 {name}、{uuid} 占位符"),
                    FieldSpec("root", "纹理根地址", "text", "CSL 来源需要填写对应皮肤站根地址")
                )
            )
        )
    )

    private val INVENTORY_SECTION = SectionSpec(
        key = "inventory",
        title = "背包图片",
        description = "自定义背包与末影箱图片的背景，图片文件放在插件 data/inventory/backgrounds/ 目录。",
        fields = listOf(
            FieldSpec("inventory.render.custom-background.enabled", "启用自定义背景", "boolean", "关闭后使用内置背景"),
            FieldSpec("inventory.render.custom-background.inventory-file", "背包背景文件", "text", "放在 data/inventory/backgrounds/ 下的文件名"),
            FieldSpec("inventory.render.custom-background.ender-chest-file", "末影箱背景文件", "text", "留空时沿用背包背景"),
            FieldSpec("inventory.render.custom-background.fit", "背景适配", "select", "cover 裁切铺满；stretch 拉伸到画布", options = listOf("cover", "stretch"))
        )
    )

    private val CHAT_AI_SECTION = SectionSpec(
        key = "chat-ai",
        title = "群聊 AI",
        description = "群里用触发词或 @ 机器人与 AI 聊天，带群内上下文。接口填 OpenAI 兼容地址即可。",
        fields = listOf(
            FieldSpec("chat-ai.enabled", "启用群聊 AI", "boolean", "关闭后群聊 AI 不响应"),
            FieldSpec("chat-ai.base-url", "接口地址", "text", "OpenAI 兼容接口地址，通常填到 /v1"),
            FieldSpec("chat-ai.api-key", "接口密钥", "password", "AI 服务密钥"),
            FieldSpec("chat-ai.model", "模型名", "text", "需与服务提供方一致"),
            FieldSpec("chat-ai.trigger", "触发词（已废弃）", "text", "现在必须 @机器人 + 非指令消息才触发聊天 AI；此项仅在消息以它开头时自动剥掉，兼容旧习惯；不 @ 不会触发"),
            FieldSpec("chat-ai.system-prompt", "系统提示词", "textarea", "留空则使用内置提示词"),
            FieldSpec("chat-ai.tools", "工具白名单", "list", "空列表允许全部工具；例如 search、get_server_status"),
            FieldSpec("chat-ai.max-context", "最大上下文条数", "number", "群聊上下文保留的消息数"),
            FieldSpec("chat-ai.think", "深度思考", "boolean", "原生推理模型用，需同时配置思考参数"),
            FieldSpec("chat-ai.think-level", "推理设置", "text", "none/minimal/low/medium/high/xhigh/max 或整数 token 预算"),
            FieldSpec("chat-ai.think-param", "思考参数名", "select", "按模型厂商选择", options = listOf("reasoning_effort", "effort", "thinking_level", "reasoning.effort", "thinking.type", "thinking_budget", "enable_thinking")),
            FieldSpec("chat-ai.compress.target", "压缩目标 token", "number", "上下文压缩后的目标长度"),
            FieldSpec("chat-ai.compress.keep", "压缩保留条数", "number", "压缩时原样保留的最近消息数")
        )
    )

    private val TTS_SECTION = SectionSpec(
        key = "tts",
        title = "语音合成 TTS",
        description = "把 AI 回复合成语音发到群。支持预制音色、自然语言描述音色与克隆音色三种模式。",
        fields = listOf(
            FieldSpec("tts.enabled", "启用 TTS", "boolean", "关闭后 speak_tts 工具不可用"),
            FieldSpec("tts.base-url", "接口地址", "text", "OpenAI 兼容接口，通常填到 /v1"),
            FieldSpec("tts.api-key", "接口密钥", "password", "TTS 服务密钥"),
            FieldSpec("tts.public-base-url", "公网地址", "text", "QQ 服务器通过它拉取音频；upload-mode=url 时需要"),
            FieldSpec("tts.upload-mode", "上传方式", "select", "url=需要公网地址；qq-upload=尝试通过 QQ 上传", options = listOf("url", "qq-upload")),
            FieldSpec("tts.format", "音频格式", "text", "如 wav、mp3"),
            FieldSpec("tts.max-per-turn", "每轮最多条数", "number", "同一轮对话允许合成的语音条数"),
            FieldSpec("tts.preset-model", "预制音色模型", "text", "mode=preset 时使用"),
            FieldSpec("tts.preset-default-voice", "默认预制音色", "text", "未指定 voice 时使用"),
            FieldSpec("tts.natural-model", "自然音色模型", "text", "mode=natural 时使用"),
            FieldSpec("tts.natural-default-voice", "默认音色描述", "text", "未指定 description 时使用"),
            FieldSpec("tts.clone-model", "克隆音色模型", "text", "mode=clone 时使用"),
            FieldSpec("tts.clone-voices-dir", "克隆音色目录", "text", "相对 data/ 目录，存放参考音频"),
            FieldSpec("tts.clone-default-voice", "默认克隆音色", "text", "默认参考音频文件名")
        )
    )

    private val SEARCH_SECTION = SectionSpec(
        key = "search",
        title = "联网搜索",
        description = "AI 联网搜索。选定服务商后通常只需填 API Key，接口地址由插件内置；custom/js 可自定义。",
        fields = listOf(
            FieldSpec("search.provider", "搜索服务商", "select", "none/exa/brave/jina/pmeta/zhipu/doubao/deepseek/custom/js", options = listOf("none", "exa", "brave", "jina", "pmeta", "zhipu", "doubao", "deepseek", "custom", "js")),
            FieldSpec("search.api-key", "API Key", "password", "搜索服务密钥"),
            FieldSpec("search.api-url", "自定义接口地址", "text", "仅 provider=custom 时必填"),
            FieldSpec("search.result-count", "结果条数", "number", "1–10，返回给 AI 的搜索结果数量"),
            FieldSpec("search.fetch-pages", "抓取网页正文", "boolean", "部分服务商支持，如 Exa、Jina、Brave"),
            FieldSpec("search.js-code", "JS 自定义搜索代码", "textarea", "仅 provider=js 时使用；可用全局函数 search(url, options) 发请求")
        )
    )

    private val NETWORK_SECTION = SectionSpec(
        key = "network",
        title = "网络与运行",
        description = "代理、存储后端、语言与诊断日志。代理对 AI 请求、搜索、TTS 与更新检查共用；修改后需重启。",
        fields = listOf(
            FieldSpec("network.proxy.enabled", "启用代理", "boolean", "启用后所有插件网络请求走同一代理"),
            FieldSpec("network.proxy.type", "代理类型", "select", "http 或 socks/socks5", options = listOf("http", "socks", "socks5")),
            FieldSpec("network.proxy.host", "代理主机", "text", "代理 IP 或域名"),
            FieldSpec("network.proxy.port", "代理端口", "number", "1–65535"),
            FieldSpec("storage.type", "状态存储", "select", "sqlite=优先从 SQLite 读取（INI 仍写盘）；其它值使用 INI 文件", options = listOf("sqlite", "ini")),
            FieldSpec("language", "消息语言", "select", "插件消息语言", options = listOf("zh_CN", "en_US")),
            FieldSpec("debug", "诊断日志", "boolean", "输出额外诊断信息；排障后建议关闭"),
            FieldSpec("proxy-bridge.enabled", "代理端桥接", "boolean", "使用 Velocity/BungeeCord 代理端时开启互通")
        )
    )

    private val JOIN_APPROVE_SECTION = SectionSpec(
        key = "join-approve",
        title = "入群审批",
        description = "自动处理入群申请。策略按顺序匹配，第一条命中的生效；都不命中则留给人工审批。需要机器人具备白名单能力。",
        fields = listOf(
            FieldSpec("join-approve.enabled", "启用自动审批", "boolean", "关闭时不自动处理入群申请"),
            FieldSpec("join-approve.interval-seconds", "轮询间隔（秒）", "number", "间隔过小可能触发平台频控"),
            FieldSpec(
                "join-approve.strategies", "审批策略", "object-list", "按顺序匹配，第一条命中的生效",
                fields = listOf(
                    FieldSpec("name", "策略名", "text"),
                    FieldSpec("mode", "动作", "select", "allow=通过；deny=拒绝", options = listOf("allow", "deny")),
                    FieldSpec("openids", "申请人 OpenID", "list", "留空对所有申请人生效"),
                    FieldSpec("reject-reason", "拒绝理由", "text", "mode=deny 时展示给申请人")
                )
            )
        )
    )

    private val REMOTE_MANAGEMENT_SECTION = SectionSpec(
        key = "remote-management", title = "独立多服务器管理",
        description = "与 WebPanel 独立。只有本地明确允许的服务、读取、写入、同步功能可以被调用；远程不能修改本节。默认关闭。",
        fields = listOf(
            FieldSpec("remote-management.enabled", "启用独立管理", "boolean"),
            FieldSpec("remote-management.services.primary.enabled", "允许此服务", "boolean"),
            FieldSpec("remote-management.services.primary.base-url", "公共服务 HTTPS 地址", "text"),
            FieldSpec("remote-management.services.primary.server-key", "服务器专属密钥", "password"),
            FieldSpec("remote-management.services.primary.permissions.read", "允许读取", "list", "status / players / inventory / logs / chat / config / qq / backups；每行一个"),
            FieldSpec("remote-management.services.primary.permissions.write", "允许写入", "list", "config / commands / qq / backups；默认不允许"),
            FieldSpec("remote-management.services.primary.permissions.sync", "允许主动同步", "list", "status / performance / players / chat；与读取权限独立"),
            FieldSpec("remote-management.services.primary.config-paths", "允许修改的配置路径", "list", "逐项允许，或 online-list.* 一类前缀；不支持全局 *。本节始终禁止远程修改。"),
            FieldSpec("remote-management.services.primary.command-allowlist", "允许执行的指令名", "list", "只允许单条指令；不支持通配符或多行"),
            FieldSpec("remote-management.services.primary.temporary-login.username", "临时链接用户名", "text"),
            FieldSpec("remote-management.services.primary.temporary-login.password", "临时链接密码", "password", "至少 12 位，仅在明确启用临时访问时使用")
        )
    )

    private val WEBPANEL_SECTION = SectionSpec(
        key = "webpanel",
        title = "WebPanel",
        description = "用于 /hb webpanel 生成在线配置页面。Base URL 留空时使用默认值；链接中的 ID 等同于配置文件访问凭证，请勿公开。",
        fields = listOf(
            FieldSpec("webpanel.base-url", "WebPanel Base URL", "text", "在线面板根地址，需指向 Cloudflare Worker 的根路径；留空使用默认值", placeholder = "https://webpanel.huhobot.dpdns.org/")
        )
    )

    private val DAILY_REPORT_SECTION = SectionSpec(
        key = "daily-report",
        title = "每日群报",
        description = "每天到设定时间向所有配置群推送过去 24 小时的在线峰值、均值、当前在线、TPS、内存与运行时长。",
        fields = listOf(
            FieldSpec("daily-report.enabled", "启用每日群报", "boolean", "关闭后不再推送"),
            FieldSpec("daily-report.time", "发送时间", "text", "24 小时制 HH:mm，例如 08:00", placeholder = "08:00")
        )
    )

    /** 全部配置分节，按此顺序渲染。 */
    val SECTIONS: List<SectionSpec> = listOf(
        BOT_SECTION,
        SERVER_SECTION,
        ONLINE_LIST_SECTION,
        INVENTORY_SECTION,
        CHAT_FORMAT_SECTION,
        PLAYER_EVENTS_SECTION,
        SERVER_NOTIFY_SECTION,
        MARKDOWN_SECTION,
        MOTD_SECTION,
        WHITELIST_SECTION,
        FILTER_SECTION,
        ADMIN_SECTION,
        FEATURES_SECTION,
        AUDIT_SECTION,
        AGENT_SECTION,
        CHAT_AI_SECTION,
        TTS_SECTION,
        SEARCH_SECTION,
        NETWORK_SECTION,
        JOIN_APPROVE_SECTION,
        COMMANDS_SECTION,
        CUSTOM_COMMANDS_SECTION,
        BINDING_SECTION,
        COMMAND_BLACKLIST_SECTION,
        WEBPANEL_SECTION,
        REMOTE_MANAGEMENT_SECTION,
        DAILY_REPORT_SECTION,
        UPDATE_CHECK_SECTION,
        PLACEHOLDER_API_SECTION
    )

    /** 序列化为前端可用的 JSON（sections 数组）。 */
    fun toJson(): String = JSON.toJSONString(SECTIONS)
}
