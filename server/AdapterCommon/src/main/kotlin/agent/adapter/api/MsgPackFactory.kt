package agent.adapter.api

import io.github.kloping.qqbot.api.v2.GroupMessageEvent

/** 将 QQ SDK 群消息转换为供平台事件和第三方插件使用的稳定快照。 */
fun GroupMessageEvent.toMsgPack(messageSequence: Int): MsgPack =
    MsgPackFactoryEngine.toMsgPack(this, messageSequence)

/** 返回带自定义命令键和参数的消息快照。 */
fun MsgPack.withCommand(rawInvocation: String): MsgPack =
    MsgPackFactoryEngine.withCommand(this, rawInvocation)
