package agent.ai

import com.alibaba.fastjson.JSON
import com.alibaba.fastjson.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64

/**
 * 多模态媒体管线：OCR（图片→文字）、ASR（语音→文字）、图像生成。
 * 优先级策略（ai.yml media 节配置）：
 * - 原生视觉开启且模型支持 → 图片 URL 直传模型（由调用方决定）；否则尝试 OCR；
 * - OCR/ASR 均为 OpenAI 兼容接口；任何失败返回占位文本，绝不中断消息流。
 */
object MediaPipeline {
    data class Config(
        val ocrBaseUrl:String="", val ocrKey:String="", val ocrModel:String="",
        val asrBaseUrl:String="", val asrKey:String="", val asrModel:String="whisper-1",
        val imageBaseUrl:String="", val imageKey:String="", val imageModel:String=""
    ){
        val ocrReady get()=ocrBaseUrl.isNotBlank()&&ocrKey.isNotBlank()&&ocrModel.isNotBlank()
        val asrReady get()=asrBaseUrl.isNotBlank()&&asrKey.isNotBlank()
        val imageReady get()=imageBaseUrl.isNotBlank()&&imageKey.isNotBlank()
    }

    fun fromProvider(p:agent.provider.ConfigProvider):Config=Config(
        p.getOcrBaseUrl()?:"",p.getOcrApiKey()?:"",p.getOcrModel()?:"gpt-4o-mini",
        p.getAsrBaseUrl()?:"",p.getAsrApiKey()?:"",p.getAsrModel()?:"whisper-1",
        p.getImageGenBaseUrl()?:"",p.getImageGenApiKey()?:"",p.getImageGenModel()?:""
    )

    private fun download(url:String,max:Int):ByteArray?{
        if(!url.startsWith("https")||url.contains("@"))return null
        return try{
            val c=URL(url).openConnection() as HttpURLConnection
            c.connectTimeout=5000;c.readTimeout=15000;c.instanceFollowRedirects=false
            c.setRequestProperty("User-Agent","PenguinAgent")
            if(c.responseCode !in 200..299)return null
            val out=ByteArrayOutputStream();val buf=ByteArray(8192)
            c.inputStream.use{input->while(true){val n=input.read(buf);if(n<0)break;if(out.size()+n>max)return null;out.write(buf,0,n)}}
            out.toByteArray()
        }catch(_:Exception){null}
    }

    private fun chat(baseUrl:String,key:String,model:String,content:Any):String?{
        return try{
            val body=JSONObject().apply{put("model",model);put("max_tokens",1024)
                put("messages",com.alibaba.fastjson.JSONArray().apply{add(JSONObject().apply{put("role","user");put("content",content)})})}
            val c=URL(baseUrl.trimEnd('/')+"/chat/completions").openConnection() as HttpURLConnection
            c.requestMethod="POST";c.doOutput=true;c.connectTimeout=8000;c.readTimeout=60000
            c.setRequestProperty("Content-Type","application/json");c.setRequestProperty("Authorization","Bearer $key")
            c.outputStream.use{it.write(body.toJSONString().toByteArray(Charsets.UTF_8))}
            if(c.responseCode !in 200..299)return null
            val response=JSON.parseObject(c.inputStream.bufferedReader().readText())
            response.getJSONArray("choices")?.getJSONObject(0)?.getJSONObject("message")?.getString("content")
        }catch(_:Exception){null}
    }

    /** 图片 → 文字描述。配置缺失或失败返回 null（调用方保留 [图片] 占位）。 */
    fun ocr(config:Config,imageUrl:String):String?{
        if(!config.ocrReady)return null
        val bytes=download(imageUrl,8*1024*1024)?:return null
        val dataUrl="data:image/png;base64,"+Base64.getEncoder().encodeToString(bytes)
        val content=com.alibaba.fastjson.JSONArray().apply{
            add(JSONObject().apply{put("type","text");put("text","请把图片中的所有文字原样转录出来；如果没有文字，用一句话描述图片内容。")})
            add(JSONObject().apply{put("type","image_url");put("image_url",JSONObject().apply{put("url",dataUrl)})})
        }
        return chat(config.ocrBaseUrl,config.ocrKey,config.ocrModel,content)?.trim()?.takeIf{it.isNotEmpty()}
    }

    /** 语音 → 文字（OpenAI audio/transcriptions 兼容）。 */
    fun transcribe(config:Config,voiceUrl:String):String?{
        if(!config.asrReady)return null
        val bytes=download(voiceUrl,16*1024*1024)?:return null
        return try{
            val boundary="----AgentMedia"+System.currentTimeMillis()
            val c=URL(config.asrBaseUrl.trimEnd('/')+"/audio/transcriptions").openConnection() as HttpURLConnection
            c.requestMethod="POST";c.doOutput=true;c.connectTimeout=8000;c.readTimeout=120000
            c.setRequestProperty("Content-Type","multipart/form-data;boundary=$boundary")
            c.setRequestProperty("Authorization","Bearer ${config.asrKey}")
            val head=("--$boundary\r\nContent-Disposition: form-data; name=\"model\"\r\n\r\n${config.asrModel}\r\n"+
                "--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"voice.bin\"\r\nContent-Type: application/octet-stream\r\n\r\n").toByteArray()
            val tail="\r\n--$boundary--\r\n".toByteArray()
            c.setFixedLengthStreamingMode(head.size+bytes.size+tail.size)
            c.outputStream.use{it.write(head);it.write(bytes);it.write(tail)}
            if(c.responseCode !in 200..299)return null
            JSON.parseObject(c.inputStream.bufferedReader().readText()).getString("text")?.trim()?.takeIf{it.isNotEmpty()}
        }catch(_:Exception){null}
    }

    /** 图像生成（OpenAI images/generations 兼容），返回可发送的 URL 或 null。 */
    fun generateImage(config:Config,prompt:String):String?{
        if(!config.imageReady||prompt.isBlank())return null
        return try{
            val body=JSONObject().apply{put("model",config.imageModel);put("prompt",prompt.take(1000));put("n",1);put("size","1024x1024")}
            val c=URL(config.imageBaseUrl.trimEnd('/')+"/images/generations").openConnection() as HttpURLConnection
            c.requestMethod="POST";c.doOutput=true;c.connectTimeout=8000;c.readTimeout=180000
            c.setRequestProperty("Content-Type","application/json");c.setRequestProperty("Authorization","Bearer ${config.imageKey}")
            c.outputStream.use{it.write(body.toJSONString().toByteArray(Charsets.UTF_8))}
            if(c.responseCode !in 200..299)return null
            val response=JSON.parseObject(c.inputStream.bufferedReader().readText())
            response.getJSONArray("data")?.getJSONObject(0)?.let{it.getString("url")?:it.getString("b64_json")}
        }catch(_:Exception){null}
    }
}
