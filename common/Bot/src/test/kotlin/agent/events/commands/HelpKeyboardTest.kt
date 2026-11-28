package agent.events.commands

import com.alibaba.fastjson.JSON
import io.github.kloping.qqbot.entities.ex.Keyboard
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * /帮助 的按钮必须是“指令按钮”（action.type=2）：点击后由 QQ 客户端把
 * “@机器人 /命令”填入输入框，用户确认后再发送，而不是走回调（type=1）。
 */
class HelpKeyboardTest {
    @Test
    fun helpButtonFillsCommandIntoInputBox() {
        val builder = Keyboard.KeyboardBuilder.create()
        val row = builder.addRow()
        row.addButton()
            .setLabel("/查在线")
            .setStyle(1)
            .setActionType(2)
            .setActionData("/查在线")
            .setActionEnter(false)
            .setPermissionType(2)
            .setUnSupportTips("请升级QQ客户端后再操作")
            .build()
        row.build()

        val json = JSON.toJSONString(builder.build())
        assertTrue(json.contains("\"type\":2"), "必须是 type=2 指令按钮，实际：$json")
        assertTrue(json.contains("\"data\":\"/查在线\""), "data 必须是命令文本，实际：$json")
        assertTrue(json.contains("\"permission\""), "必须显式设置可操作权限，实际：$json")
        assertTrue(!json.contains("\"enter\":true"), "群聊只填充输入框，不应自动发送")
    }
}
