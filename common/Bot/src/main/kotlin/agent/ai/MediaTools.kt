package agent.ai

import com.alibaba.fastjson.JSONArray
import com.alibaba.fastjson.JSONObject

/** 媒体生成/识别的 Agent 工具面：generate_image（可先自查再发送）、ocr_image。 */
object MediaTools {
    const val TOOL_GENERATE_IMAGE = "generate_image"
    const val TOOL_OCR_IMAGE = "ocr_image"
    val NAMES = setOf(TOOL_GENERATE_IMAGE, TOOL_OCR_IMAGE)

    fun definitions(): JSONArray = JSONArray().apply {
        add(JSONObject().apply{
            put("type","function");put("function",JSONObject().apply{
                put("name",TOOL_GENERATE_IMAGE)
                put("description","按文字描述生成一张图片，并返回可直接发送的图片链接。生成后你可以用视觉/OCR 自查，再决定是否展示。")
                put("parameters",JSONObject().apply{
                    put("type","object")
                    put("properties",JSONObject().apply{put("prompt",JSONObject().apply{put("type","string");put("maxLength",1000)})})
                    put("required",JSONArray(listOf("prompt")))})})})
        add(JSONObject().apply{
            put("type","function");put("function",JSONObject().apply{
                put("name",TOOL_OCR_IMAGE)
                put("description","读取一个公开 HTTPS 图片：转录其中的文字；没有文字时描述内容。")
                put("parameters",JSONObject().apply{
                    put("type","object")
                    put("properties",JSONObject().apply{put("url",JSONObject().apply{put("type","string");put("maxLength",2000)})})
                    put("required",JSONArray(listOf("url")))})})})
    }

    fun execute(plugin: agent.HuHoBot, name: String, args: JSONObject): AgentTools.ToolResult {
        val config = MediaPipeline.fromProvider(plugin)
        return when (name) {
            TOOL_GENERATE_IMAGE -> {
                if (!config.imageReady) return AgentTools.ToolResult("图像生成未配置（ai.yml media.image-gen）。")
                val url = MediaPipeline.generateImage(config, args.getString("prompt").orEmpty())
                if (url == null) AgentTools.ToolResult("图像生成失败，请稍后重试或调整描述。")
                else AgentTools.ToolResult("图片已生成，发送该链接即可展示：$url","图片已生成","生成完成，请通过链接查看。")
            }
            TOOL_OCR_IMAGE -> {
                val text = MediaPipeline.ocr(config, args.getString("url").orEmpty())
                if (text == null) AgentTools.ToolResult("图片读取失败：未配置 OCR 或地址不可用。")
                else AgentTools.ToolResult(text)
            }
            else -> AgentTools.ToolResult("未知媒体工具。")
        }
    }
}
