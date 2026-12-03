package agent.spigot.remote

import agent.remote.RemoteDenied
import agent.spigot.HuHoBotSpigot
import com.alibaba.fastjson.JSONObject
import org.bukkit.configuration.file.YamlConfiguration
import java.io.File
import java.security.MessageDigest

/** ai.yml 的远程读取/写入（独立于 config.yml 的 ai 配置文件）。写入带 revision 防并发覆盖。 */
object AiConfigSupport {
    private fun file(plugin:HuHoBotSpigot)=File(plugin.dataFolder,"ai.yml")
    private fun sha(text:String)=MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it)}

    private val sensitivePath=Regex("api-key|api_key|secret|password|token|(^|\\.)keys($|\\.)", RegexOption.IGNORE_CASE)
    private const val MASK="••••••••"

    /** 读取时密钥类路径只回传占位符：控制台看不到真实密钥；写入时占位符=未修改。 */
    private fun flatten(loaded:YamlConfiguration,root:JSONObject){
        for(key in loaded.getKeys(true)){
            val value=loaded.get(key)?:continue
            if(value is org.bukkit.configuration.ConfigurationSection)continue
            root[key]=when{
                sensitivePath.containsMatchIn(key) && value.toString().isNotBlank() -> MASK
                value is Number || value is Boolean -> value
                value is List<*> -> com.alibaba.fastjson.JSONArray(value)
                else -> value.toString()
            }
        }
    }

    fun handle(plugin:HuHoBotSpigot,operation:String,args:JSONObject):JSONObject{
        val file=file(plugin)
        if(operation=="ai.read"){
            val text=if(file.isFile)file.readText(Charsets.UTF_8) else ""
            val values=JSONObject()
            if(file.isFile)flatten(YamlConfiguration().apply{loadFromString(text)},values)
            return JSONObject().apply{put("values",values);put("revision",if(text.isEmpty())"" else sha(text))}
        }
        if(!file.isFile)throw RemoteDenied(404,"ai.yml 不存在；请先启用插件生成默认配置")
        val text=file.readText(Charsets.UTF_8)
        val expected=args.getString("revision").orEmpty()
        if(expected.isNotEmpty()&&expected!=sha(text))throw RemoteDenied(409,"ai.yml 已被其他修改更新，请刷新后重试")
        val changes=args.getJSONObject("changes")?:throw RemoteDenied(400,"缺少要写入的配置项")
        val loaded=YamlConfiguration().apply{loadFromString(text)}
        for(key in changes.keys){
            if(key.length>200||key.contains(".."))throw RemoteDenied(400,"配置路径无效：$key")
            val value=changes.get(key)
            if(value==MASK)continue // 占位符=未修改，绝不能把掩码写进真实密钥
            when(value){
                is com.alibaba.fastjson.JSONArray -> loaded.set(key,value.map{it})
                is Number, is Boolean -> loaded.set(key,value)
                is String -> loaded.set(key,value)
                null -> loaded.set(key,null)
                else -> throw RemoteDenied(400,"配置项类型不支持：$key")
            }
        }
        file.writeText(loaded.saveToString())
        return JSONObject().apply{put("ok",true);put("revision",sha(file.readText(Charsets.UTF_8)))}
    }
}

/** 记忆库只读视图：节点 + 连接导出（供管理页渲染蜘蛛网）。 */
fun handleMemoryGraph(plugin:HuHoBotSpigot,args:JSONObject):JSONObject{
    val bank=args.getString("bank")?.trim().orEmpty().ifEmpty{"default"}
    require(Regex("[A-Za-z0-9_\\-\\u4e00-\\u9fa5]{1,32}").matches(bank)){"记忆库名称无效"}
    val graph=agent.ai.MemoryGraph(java.io.File(java.io.File(plugin.dataFolder,"agent-memory-graph"),"$bank.json"))
    val nodes=com.alibaba.fastjson.JSONArray()
    for(n in graph.all())nodes.add(com.alibaba.fastjson.JSONObject().apply{put("id",n.id);put("title",n.title);put("body",n.body.take(600));put("tags",com.alibaba.fastjson.JSONArray(n.tags))})
    return JSONObject().apply{put("bank",bank);put("nodes",nodes);put("links",com.alibaba.fastjson.JSONArray().apply{for(l in graph.allLinks())add(com.alibaba.fastjson.JSONObject().apply{put("from",l.from);put("to",l.to);put("label",l.label)})})}
}

/** 记忆库编辑：create / update / delete / link。 */
fun handleMemoryGraphWrite(plugin:HuHoBotSpigot,args:JSONObject):JSONObject{
    val bank=args.getString("bank")?.trim().orEmpty().ifEmpty{"default"}
    require(Regex("[A-Za-z0-9_\\-\\u4e00-\\u9fa5]{1,32}").matches(bank)){"记忆库名称无效"}
    val graph=agent.ai.MemoryGraph(java.io.File(java.io.File(plugin.dataFolder,"agent-memory-graph"),"$bank.json"))
    val action=args.getString("action")?:""
    return when(action){
        "create"->{
            val node=graph.create(args.getString("title")?:"",args.getString("body")?:"",
                args.getJSONArray("tags")?.map{it.toString()}?:emptyList(),
                args.getJSONArray("links")?.mapNotNull{r->(r as? com.alibaba.fastjson.JSONArray)?.takeIf{it.size==2}?.let{it[0].toString() to it[1].toString()}}?:emptyList())
            JSONObject().apply{put("ok",true);put("id",node.id);put("title",node.title)}
        }
        "update"->{
            val node=graph.update(args.getString("id")?:"",body=args.getString("body"),title=args.getString("title"),
                tags=args.getJSONArray("tags")?.map{it.toString()})?:throw RemoteDenied(404,"记忆不存在")
            JSONObject().apply{put("ok",true);put("id",node.id)}
        }
        "delete"->JSONObject().apply{put("ok",graph.remove(args.getString("id")?:""))}
        "link"->JSONObject().apply{put("ok",graph.connect(args.getString("from")?:"",args.getString("to")?:"",args.getString("label")?:"关联"))}
        else->throw RemoteDenied(400,"不支持的记忆操作：$action")
    }
}
