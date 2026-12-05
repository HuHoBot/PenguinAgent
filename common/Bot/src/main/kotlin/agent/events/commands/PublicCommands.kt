package agent.events.commands

import agent.HuHoBot
import agent.NicknameManager
import agent.QClient
import agent.addon.AddonManager
import agent.onlinelist.OnlineListBridge
import agent.onlinelist.OnlineListImageReply
import agent.state.CommandRepositories
import io.github.kloping.qqbot.api.v2.GroupMessageEvent
import io.github.kloping.qqbot.entities.ex.Keyboard

/** 普通群成员可使用的命令。 */
class PublicCommands : CommandSupport() {

    companion object {
        /**
         * 帮助列表的优先顺序：按日常使用频率估计，高频命令排在最前（第一页就能看到）。
         * 未列出的命令按名称排序，排在后面。
         */
        private val POPULAR_ORDER = listOf(
            // 最常用：查在线、绑定、服务器状态，以及管理员的执行入口
            "查在线", "绑定", "我的绑定", "motd", "执行命令", "agent", "我的背包", "聊天记录", "帮助",
            "玩家聊天", "我的末影箱", "版本", "执行", "查信息", "发信息",
            "MC显示名称", "QQ显示名称", "在线服务器", "解除绑定", "锁定", "解除锁定",
            "addons",
            // 其余管理员操作
            "踢人", "撤回", "背包查看", "查管理", "加管理",
            "删管理", "强制解绑", "全量", "聊天状态", "聊天清空", "聊天压缩",
            "末影箱查看", "管理员执行", "添加白名单", "删除白名单", "查白名单",
            "背包物品查询", "末影箱物品查询", "添加免验证", "取消免验证",
            "newsession", "stop", "压缩", "压缩token", "压缩保留", "删除信息",
            "管理方式", "blockMotd", "unblockMotd"
        )
    }

    @Commands(command = "查信息", describe = "查询 OpenId 信息")
    fun queryInfo(plugin: HuHoBot, event: GroupMessageEvent, params: String) {
        if (params.isBlank()) {
            reply(
                plugin,
                event,
                "你的OpenId:${userId(event)}\n群的OpenId:${groupId(event)}"
            )
            return
        }

        if (!requireAdmin(plugin, event)) return
        // 认证命令已移除：这里只保留管理员查询 OpenId 的用途。
    }

    @Commands(command = "发信息", describe = "发送消息到游戏服务器")
    fun sendGameMessage(plugin: HuHoBot, event: GroupMessageEvent, params: String) {
        if (params.isBlank()) return

        val filtered = plugin.auditText(params)
        if (plugin.getChatFormat().postChat) {
            // 绑定：如果发送者绑定了角色，使用游戏ID作为发送者名
            val senderId = userId(event)
            val binding = CommandRepositories.bindings.getBinding(senderId)
            val senderName = if (binding != null) {
                when (binding.mcDisplayNameMode) {
                    "MC" -> binding.playerName
                    else -> binding.qqUsername.ifEmpty { NicknameManager.getNickname(senderId) } ?: senderId
                }
            } else {
                NicknameManager.getNickname(senderId) ?: senderId
            }
            val formatted = plugin.formatGroupMessage(senderName, filtered)
            val colored = formatted.replace(Regex("&([0-9a-fk-orA-FK-OR])")) { "§${it.groupValues[1].lowercase()}" }
            plugin.broadcastMessage(colored)
        } else {
            sendMessage(event, "群聊转发功能已关闭")
        }
    }

    @Commands(command = "查在线", describe = "查询在线玩家列表")
    fun queryOnline(plugin: HuHoBot, event: GroupMessageEvent, params: String) {
        val requested = params.trim()
        // 本地渲染支持分页：/查在线 [页码]，缺省为第 1 页
        val requestedPage = if (requested.isEmpty()) 1 else requested.toIntOrNull()
        if (requestedPage == null || requestedPage < 1) {
            reply(plugin, event, "用法: /查在线 [页码]\n示例: /查在线 1")
            return
        }

        // 平台支持本地渲染时（Spigot/Paper），优先发送本地渲染的在线列表图片
        val handled = OnlineListBridge.handle(groupId(event), requestedPage, object : OnlineListImageReply {
            override fun image(png: ByteArray) {
                replyWithImgBytes(plugin, event, " ", png)
            }

            override fun text(message: String) {
                reply(plugin, event, message)
            }

            override fun busy() {
                reply(plugin, event, "在线列表正在生成，请稍候再试。")
            }

            override fun outOfRange(page: Int, totalPages: Int) {
                reply(plugin, event, "没有第 $page 页，当前共 $totalPages 页。")
            }

            override fun failed(message: String) {
                plugin.log_warning("查在线图片发送失败: $message")
                reply(plugin, event, "在线列表生成或发送失败，请稍后再试。")
            }
        })
        if (handled) return

        val onlineList = plugin.getOnlineList()

        val motd = plugin.getMotd()
        val timestampSeconds = System.currentTimeMillis() / 1000
        val imgUrl = motd.api
            .replace("{ip}", motd.serverIP)
            .replace("{port}", motd.serverPort.toString())+"&${timestampSeconds}"



        if (!motd.useMarkdown) {
            val formattedPlayerList = onlineList.mapIndexed { _, name -> name }.joinToString("\n")
            val formatedText = plugin.applyPlaceholders(
                null,
                motd.text
                    .replace("{online}", onlineList.count().toString())
                    .replace("{players}", formattedPlayerList)
            )
            if (motd.postImg) {
                replyWithImg(plugin, event, formatedText, imgUrl)
            } else {
                reply(plugin, event, formatedText)
            }
            return
        }
        //开启Markdown
        var markdown = plugin.getMarkdown("queryOnline")
        if (markdown == null) {
            sendMessage(event, "未找到 Markdown 模板：queryOnline")
            return
        }

        val formattedPlayerList = onlineList.mapIndexed { index, name -> "${index + 1}. **${QClient.escapeMarkdown(name)}**" }.joinToString("\n")

        //替换文本内容
        markdown = plugin.applyPlaceholders(
            null,
            markdown
                .replace("{{.server}}", plugin.getServerName())
                .replace("{{.img_url}}", imgUrl)
                .replace("{{.player}}", formattedPlayerList)
                .replace("{{.online_num}}", onlineList.count().toString())
        )

        plugin.replyMarkdown(event, markdown)
    }

    @Commands(command = "在线服务器", describe = "查看已连接服务器")
    fun queryServers(plugin: HuHoBot, event: GroupMessageEvent, params: String) {
        reply(plugin, event, "当前已连接服务器：${plugin.getBotName()}")
    }


    @Commands(command = "我的绑定", describe = "查看我的绑定角色卡片")
    fun myBindingCard(plugin: HuHoBot, event: GroupMessageEvent, params: String) {
        if (!plugin.isBindingCardEnabled()) {
            reply(plugin, event, "绑定卡片功能未开启：请在 config.yml 将 binding.card.enabled 设为 true")
            return
        }
        val userId = event.sender?.openid ?: event.sender?.id ?: ""
        if (userId.isBlank()) { reply(plugin, event, "无法识别发送者。"); return }
        val png = plugin.getBindingCardImage(userId)
        if (png == null) { reply(plugin, event, "你还没有绑定角色，先发「绑定 <游戏ID>」完成绑定。"); return }
        replyWithImgBytes(plugin, event, "我的绑定", png)
    }
    @Commands(command = "玩家信息", describe = "查看指定玩家的战斗与在线统计卡片，用法：玩家信息 <玩家名>")
    fun playerInfo(plugin: HuHoBot, event: GroupMessageEvent, params: String) {
        val name = params.trim()
        if (name.isEmpty() || name.contains(' ')) {
            reply(plugin, event, "用法：玩家信息 <我的世界玩家名>")
            return
        }
        val png = plugin.getPlayerInfoCardImage(name)
        if (png == null) {
            reply(plugin, event, "未找到玩家 $name 的记录（该玩家需至少进服一次，且服务器已开启统计）。")
            return
        }
        replyWithImgBytes(plugin, event, "玩家信息 · $name", png)
    }

    @Commands(command = "帮助", describe = "查看所有命令帮助（点按钮自动填入命令）")
    fun help(plugin: HuHoBot, event: GroupMessageEvent, params: String) {
        val requestedPage = params.trim().toIntOrNull()?.coerceAtLeast(1) ?: 1

        // 收集三处命令，按 key 去重并保留优先级最高的来源
        val addonCmdMap = mutableMapOf<String, Pair<RegisteredCommand, String>>()
        for (addon in AddonManager.allAddons()) {
            for (cmd in AddonManager.commandsOf(addon.name)) {
                addonCmdMap.putIfAbsent(cmd.command, cmd to addon.name)
            }
        }
        val customCmdMap = CustomCommandRegistry.snapshot().associateBy { it.key }
        val builtInCmdMap = BaseCommand.allCommands().associateBy { it.command }

        // 优先级：扩展 > 内置 > 自定义
        val addonKeys = addonCmdMap.keys
        val builtInKeys = builtInCmdMap.keys.filter { it !in addonKeys }.toSet()
        val customKeys = customCmdMap.keys.filter { it !in addonKeys && it !in builtInKeys }.toSet()

        data class HelpRow(val name: String, val description: String, val onlyAdmin: Boolean)
        val rows = mutableListOf<HelpRow>()
        for (key in builtInKeys) {
            val cmd = builtInCmdMap.getValue(key)
            rows += HelpRow(cmd.command, cmd.describe, cmd.onlyAdmin)
        }
        for (key in customKeys) {
            val cmd = customCmdMap.getValue(key)
            rows += HelpRow(cmd.key, "${cmd.command}（自定义）", cmd.permission > 0)
        }
        for ((cmd, addonName) in addonCmdMap.values) {
            rows += HelpRow(cmd.command, "${cmd.describe}（扩展：$addonName）", cmd.onlyAdmin)
        }

        // 管理员命令只展示给管理员；非管理员连按钮也看不到，避免点了没权限
        val admin = isAdmin(plugin, event)
        val rank = compareBy<HelpRow> { POPULAR_ORDER.indexOf(it.name).let { i -> if (i < 0) Int.MAX_VALUE else i } }
            .thenBy { it.name }
        val visible = rows.filter { !it.onlyAdmin || admin }
            .distinctBy { it.name }
            .sortedWith(rank)
        if (visible.isEmpty()) {
            reply(plugin, event, "当前没有可用命令。")
            return
        }

        // 每页 12 个命令（3 行 × 4 按钮），再占一行翻页按钮，控制在 QQ 键盘行列限制内
        val pageSize = 12
        val totalPages = (visible.size + pageSize - 1) / pageSize
        val page = requestedPage.coerceAtMost(totalPages)
        val slice = visible.drop((page - 1) * pageSize).take(pageSize)

        val md = StringBuilder()
        md.appendLine("# HuHoBot 命令帮助（第 $page/$totalPages 页）")
        md.appendLine()
        md.appendLine("点下方按钮会把命令填进输入框，确认后发送即可。")
        md.appendLine()
        for (row in slice) {
            val permission = if (row.onlyAdmin) "管理员" else "公开"
            md.appendLine("- **/${row.name}** — ${row.description}（$permission）")
        }

        // 指令按钮（type=2）：客户端自动把 @机器人 + data 插入输入框，用户确认后发送。
        // enter 保持 false：群聊场景不支持自动发送，只做填充；permission=2 所有人可点。
        val builder = Keyboard.KeyboardBuilder.create()
        var rowBuilder = builder.addRow()
        slice.forEachIndexed { index, row ->
            if (index > 0 && index % 4 == 0) {
                rowBuilder.build()
                rowBuilder = builder.addRow()
            }
            val label = if (row.name.length <= 10) row.name else row.name.take(9) + "…"
            rowBuilder.addButton()
                .setLabel(label)
                .setStyle(1)
                .setActionType(2)
                .setActionData("/${row.name}")
                .setActionEnter(false)
                .setPermissionType(2)
                .setUnSupportTips("请升级QQ客户端后再操作")
                .build()
        }
        rowBuilder.build()

        if (totalPages > 1) {
            val nav = builder.addRow()
            if (page > 1) {
                nav.addButton()
                    .setLabel("上一页")
                    .setStyle(0)
                    .setActionType(2)
                    .setActionData("/帮助 ${page - 1}")
                    .setActionEnter(false)
                    .setPermissionType(2)
                    .build()
            }
            if (page < totalPages) {
                nav.addButton()
                    .setLabel("下一页")
                    .setStyle(0)
                    .setActionType(2)
                    .setActionData("/帮助 ${page + 1}")
                    .setActionEnter(false)
                    .setPermissionType(2)
                    .build()
            }
            nav.build()
        }

        plugin.replyMarkdownPersistent(event, md.toString().trimEnd(), builder.build())
    }

    @Commands(command = "执行", describe = "执行自定义命令")
    fun runCustomCommand(plugin: HuHoBot, event: GroupMessageEvent, params: String) {
        if (params.isBlank()) {
            sendMessage(event, "参数不正确")
            return
        }
        executeCustomCommand(plugin, event, params, admin = isAdmin(plugin, event))
    }

    @Commands(command = "addons", describe = "查看已安装的扩展")
    fun listAddons(plugin: HuHoBot, event: GroupMessageEvent, params: String) {
        val addons = AddonManager.allAddons()
        if (addons.isEmpty()) {
            reply(plugin, event, "当前没有已安装的扩展。")
            return
        }

        val md = StringBuilder()
        md.appendLine("# 已安装的扩展")
        md.appendLine()
        md.appendLine("| 名称 | 版本 | 说明 | 作者 | 命令数 |")
        md.appendLine("| --- | --- | --- | --- | --- |")
        for (addon in addons) {
            val cmdCount = AddonManager.commandsOf(addon.name).size
            val desc = addon.description.ifEmpty { "-" }
            val author = addon.author.ifEmpty { "-" }
            md.appendLine("| ${addon.name} | ${addon.version} | $desc | $author | $cmdCount |")
        }

        plugin.replyMarkdown(event, md.toString().trimEnd())
    }

}
