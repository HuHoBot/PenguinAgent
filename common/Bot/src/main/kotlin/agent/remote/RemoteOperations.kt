package agent.remote

import agent.HuHoBot
import agent.QClient
import agent.web.WebUiSchema
import com.alibaba.fastjson.JSON
import com.alibaba.fastjson.JSONObject
import java.io.File
import java.lang.management.ManagementFactory
import java.nio.ByteBuffer
import java.util.Base64
import java.util.concurrent.TimeUnit

class RemoteDenied(val code: Int,message: String): IllegalArgumentException(message)
object RemoteOperations {
    const val MASK="••••••••"
    private val sensitive=Regex("(?i)(^|[._-])(password|passwd|secret|api[-_]?key|server[-_]?key|access[-_]?token|refresh[-_]?token|token|authorization|cookie|extra[-_]?headers|headers)($|[._-])")
    fun safeValues(values: Map<String,Any?>,hideRemote: Boolean=true): Map<String,Any?> = values.filterKeys { !hideRemote || !it.startsWith("remote-management") }.mapValues { (key,value) ->
        if(sensitive.containsMatchIn(key) && value!=null && value!="")MASK else when(value){is Map<*,*> -> safeValues(value.entries.associate { it.key.toString() to it.value },hideRemote);else -> value}
    }
    fun directory(plugin: HuHoBot,service: RemoteService?): File {
        val active=service?:RemotePolicy.load(plugin.getConfigFile()).firstOrNull()
        return File(plugin.getDataDirectory()?:throw RemoteDenied(503,"无法确定服务器数据目录"),"remote-management/${active?.id?:"local-ui"}")
    }
    fun status(plugin: HuHoBot): JSONObject=JSONObject().apply {
        put("name",plugin.getServerName());put("platform",plugin.getPlatform());put("version",plugin.getPluginVersion())
        put("uptime",ManagementFactory.getRuntimeMXBean().uptime)
        val runtime=Runtime.getRuntime();put("memoryUsed",runtime.totalMemory()-runtime.freeMemory());put("memoryMax",runtime.maxMemory())
        val specific=plugin.remoteManagementOperation("status.read",JSONObject());if(specific!=null)putAll(specific)
    }
    fun execute(plugin: HuHoBot,service: RemoteService?,operation: String,args: JSONObject): JSONObject {
        if(service!=null&&!service.allows(operation))throw RemoteDenied(403,"服主未在本地配置中允许此功能")
        if(operation !in RemotePolicy.OPERATIONS || operation.endsWith(".sync"))throw RemoteDenied(400,"不支持的操作")
        return when(operation){
            "status.read" -> status(plugin)
            "config.read" -> JSONObject().apply {
                put("schema",JSON.parseArray(WebUiSchema.toJson()).filter { (it as? JSONObject)?.getString("key")!="remote-management" })
                put("values",safeValues(plugin.getWebUiConfigValues()));put("revision",revision(plugin));put("writablePaths",service?.configPaths?.toList())
            }
            "config.write" -> save(plugin,service,args)
            "backups.restore" -> {
                val store=RemoteBackups(directory(plugin,service))
                val backup=if(service==null||store.local())store.read().firstOrNull {it.getString("id")==args.getString("backup_id")} else args.getJSONObject("backup")
                if(backup==null)throw RemoteDenied(404,"备份不存在")
                val text=store.crypto.restore(backup.getString("ciphertext"))
                val parsed=plugin.remoteManagementOperation("backup.changes",JSONObject().apply {put("content",text)})?:throw RemoteDenied(501,"当前服务端不支持恢复配置")
                val permitted=JSONObject()
                fun collect(prefix: String,value: Any?){
                    if(value is Map<*,*>){value.forEach {(k,v)->collect(if(prefix.isBlank())k.toString() else "$prefix.$k",v)};return}
                    if(service==null||service.allowsPath(prefix))permitted[prefix]=value
                }
                parsed.forEach {(k,v)->collect(k,v)}
                fun removed(prefix: String,value: Any?){
                    if(value is Map<*,*>){value.forEach {(k,v)->removed(if(prefix.isBlank())k.toString() else "$prefix.$k",v)};return}
                    if(!permitted.containsKey(prefix) && (service==null||service.allowsPath(prefix)))permitted[prefix]=null
                }
                plugin.getWebUiConfigValues().forEach {(k,v)->removed(k,v)}

                save(plugin,service,JSONObject().apply {put("revision",args.getString("revision"));put("changes",permitted)},"backups.restore")
            }

            "commands.execute" -> {
                val command=args.getString("command")?.trim().orEmpty()
                if(service!=null&&!service.allowsCommand(command))throw RemoteDenied(403,"本地指令允许列表未允许此指令")
                if(command.isBlank()||command.length>512||command.any { it=='\n'||it=='\r'||it=='\u0000' })throw RemoteDenied(400,"指令格式无效")
                val output=plugin.dispatchCommand(command).get(20,TimeUnit.SECONDS).getRawString()
                JSONObject().apply { put("output",output.take(64000));put("confirmed",true) }
            }
            "logs.read" -> JSONObject().apply { val text=plugin.getServerLogs(args.getIntValue("limit").takeIf { it>0 }?.coerceAtMost(200)?:100,args.getString("query")?.take(100)); val category=args.getString("category")?.trim().orEmpty(); val filtered=if(category.isEmpty())text else text.lines().filter { it.contains(category,true) }.joinToString("\n"); put("text",filtered.takeLast(64000)); if(category.isNotEmpty())put("category",category) }
            "players.read" -> plugin.remoteManagementOperation(operation,args) ?: JSONObject().apply {
                val q=args.getString("query").orEmpty().take(80);val offset=args.getIntValue("offset").coerceIn(0,1000000);val limit=(args.getIntValue("limit").takeIf { it>0 }?:30).coerceAtMost(50)
                val names=plugin.getOnlineList().filter { it.contains(q,true) }.sorted();put("players",names.drop(offset).take(limit).map { mapOf("name" to it,"online" to true) });put("next",(offset+limit).takeIf { it<names.size });put("total",names.size);put("scope","online")
            }
            "qq.read" -> JSONObject().apply { put("connected",QClient.getStarter()!=null);put("groups",plugin.getGroupOpenIdList());put("qr",plugin.getQrAuthState()) }
            "qq.write" -> JSONObject().apply {
                val action=args.getString("action");put("accepted",when(action){"start"->plugin.startQrAuth();"cancel"->plugin.cancelQrAuth();else->throw RemoteDenied(400,"不支持的授权操作")})
            }
            "backups.read" -> JSONObject().apply { put("backups",RemoteBackups(directory(plugin,service)).metadata()) }
            "storage.read" -> RemoteDataStore(directory(plugin,service)).report()
            "ai.config.read" -> plugin.remoteManagementOperation("ai.read",args) ?: throw RemoteDenied(501,"当前服务端不支持 AI 配置读写")
            "ai.config.write" -> plugin.remoteManagementOperation("ai.write",args) ?: throw RemoteDenied(501,"当前服务端不支持 AI 配置读写")
            "memory.graph.read" -> plugin.remoteManagementOperation("memory.graph",args) ?: throw RemoteDenied(501,"当前服务端不支持记忆库查看")
            "memory.graph.write" -> plugin.remoteManagementOperation("memory.graph.write",args) ?: throw RemoteDenied(501,"当前服务端不支持记忆库编辑")
            "storage.write" -> {
                val store=RemoteDataStore(directory(plugin,service));val action=args.getString("action")?:throw RemoteDenied(400,"缺少存储迁移动作")
                when(action){
                    "prepare" -> {
                        val encoded=args.getString("packageBase64")?:throw RemoteDenied(400,"缺少迁移数据包")
                        if(encoded.length>1200000)throw RemoteDenied(413,"迁移数据包超过安全上限")
                        val bytes=runCatching {Base64.getDecoder().decode(encoded)}.getOrElse {throw RemoteDenied(400,"迁移数据包编码无效")}
                        val text=runCatching {Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()}.getOrElse {throw RemoteDenied(400,"迁移数据包不是有效 UTF-8")}
                        store.prepare(text,args.getString("sha256")?:"")
                    }
                    "activate" -> store.activate(args.getString("sha256")?:"")
                    "cancel" -> store.cancel(args.getString("sha256")?:"")
                    else -> throw RemoteDenied(400,"不支持的存储迁移动作")
                }
            }
            "bridge.read" -> JSONObject().apply {
                put("bridge", JSON.toJSON(agent.bridge.BridgeServer.snapshot()))
                put("cmdResults", JSON.toJSON(agent.web.BridgeEvents.snapshot()))
            }
            "bridge.cmd.write" -> {
                val command=args.getString("command").orEmpty().trim()
                if(command.isEmpty())throw RemoteDenied(400,"命令不能为空")
                if(command.length>256||command.any{it=='\n'||it=='\r'||it=='\u0000'})throw RemoteDenied(400,"命令格式不正确")
                val target=args.getString("server").orEmpty().trim()
                val snap=agent.bridge.BridgeServer.snapshot()
                @Suppress("UNCHECKED_CAST")
                val servers=(snap["servers"] as? List<Map<String,Any>>).orEmpty()
                val names=servers.filter { it["connected"]==true && (target.isEmpty()||it["name"]==target) }.map { it["name"].toString() }
                if(names.isEmpty())throw RemoteDenied(404,"没有已连接的桥客户端" + if(target.isEmpty()) "" else "（$target）")
                val id="w"+System.nanoTime()
                agent.bridge.BridgeServer.sendCommand(names,id,command)
                JSONObject().apply { put("sent",names);put("id",id) }
            }
            "feedback.read" -> {
                val store=RemoteDataStore(directory(plugin,service))
                if(store.isLocal())store.feedback(args) else plugin.remoteManagementOperation(operation,args)?:throw RemoteDenied(501,"当前服务器不支持反馈读取")
            }
            "feedback.write" -> RemoteDataStore(directory(plugin,service)).writeFeedback(args)
            else -> plugin.remoteManagementOperation(operation,args) ?: throw RemoteDenied(501,"当前服务端不支持此功能")
        }
    }
    fun revision(plugin: HuHoBot): String=RemoteCrypto.sha256(plugin.getConfigFile()?.readText(Charsets.UTF_8)?:"")
    @Synchronized private fun save(plugin: HuHoBot,service: RemoteService?,args: JSONObject,operation: String="config.write"): JSONObject {
        val file=plugin.getConfigFile()?:throw RemoteDenied(503,"配置文件不可用")
        val before=file.readText(Charsets.UTF_8);val revision=RemoteCrypto.sha256(before)
        if(args.getString("revision")!=revision)throw RemoteDenied(409,"配置已改变，请重新读取后再保存")
        val input=args.getJSONObject("changes")?:throw RemoteDenied(400,"缺少配置变更")
        val changes=JSONObject()
        fun flatten(prefix: String,value: Any?){
            if(value is Map<*,*>){value.forEach { (k,v)->flatten(if(prefix.isBlank())k.toString() else "$prefix.$k",v) };return}
            if(value==MASK)return
            if(service!=null&&!service.allowsPath(prefix))throw RemoteDenied(403,"本地配置未允许修改：$prefix")
            changes[prefix]=value
        }
        input.forEach { (k,v)->flatten(k,v) }
        if(changes.isEmpty())return JSONObject().apply { put("unchanged",true);put("revision",revision) }
        val backups=RemoteBackups(directory(plugin,service));val backup=backups.prepare(before)
        // Durable, encrypted recovery record exists before the file can change. A timeout
        // must not lose the old configuration or evict the two confirmed snapshots.
        val recovery=File(backups.directory,"save-recovery.json")
        RemoteCrypto.atomic(recovery,backup.toJSONString())

        if(!plugin.applyManagedWebUiConfigChanges(changes,revision) { service==null || RemotePolicy.load(file).any { current -> current.id==service.id && current.key==service.key && current.baseUrl==service.baseUrl && current.allows(operation) && changes.keys.all(current::allowsPath) } })throw RemoteDenied(503,"服务器未确认配置保存，请核对实际配置后重试")
        if(backups.local()||service==null){backups.commit(backup);recovery.delete()}
        return JSONObject().apply { put("revision",revision(plugin));put("backup",backup);put("confirmed",true) }
    }
}
