package agent.remote

import agent.HuHoBot
import com.alibaba.fastjson.JSON
import com.alibaba.fastjson.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Outbound HTTPS only: no public game port, remote shell, inbound listener or WebPanel upload. */
object RemoteManagement {
    private val workers=ConcurrentHashMap<String,Worker>()
    private var scheduler: java.util.concurrent.ScheduledExecutorService?=null
    @Synchronized fun start(plugin: HuHoBot){
        if(scheduler!=null)return
        scheduler=Executors.newSingleThreadScheduledExecutor { r->Thread(r,"HuHoBot-RemotePolicy").apply {isDaemon=true} }.also {
            it.scheduleWithFixedDelay({runCatching { reconcile(plugin) }},0,2,TimeUnit.SECONDS)
        }
    }
    private fun reconcile(plugin: HuHoBot){
        val allowed=RemotePolicy.load(plugin.getConfigFile()).associateBy { it.id }
        workers.entries.toList().forEach { (id,worker)->
            val next=allowed[id]
            if(next==null || next.baseUrl!=worker.service.baseUrl || next.key!=worker.service.key){workers.remove(id)?.close()}
        }
        allowed.forEach { (id,service)->workers.computeIfAbsent(id){Worker(plugin,service).also(Worker::start)} }
    }
    @Synchronized fun stop(){scheduler?.shutdownNow();scheduler=null;val closers=workers.values.mapNotNull {it.close(true)};workers.clear();closers.forEach {runCatching {it.join(1200)}}}
    fun temporaryLink(serviceId: String="primary"): java.util.concurrent.CompletableFuture<String> {
        val worker=workers[serviceId]?:return java.util.concurrent.CompletableFuture<String>().apply {completeExceptionally(IllegalStateException("该管理服务尚未在本地启用"))}
        return worker.mint()
    }
    fun sendTemporaryLink(plugin: HuHoBot,serviceId: String="primary",send: (String)->Unit){
        plugin.submitAsync(Runnable {
            val message=runCatching {temporaryLink(serviceId).get(45,TimeUnit.SECONDS)}.getOrElse {"未能生成临时链接；请检查本地服务配置、连接和临时访问凭据。"}
            plugin.submit(Runnable {send(message)})
        })
    }
    fun status(): List<Map<String,Any?>> = workers.values.map { mapOf("id" to it.service.id,"connected" to (System.currentTimeMillis()-it.lastSeen<45000),"lastSeen" to it.lastSeen,"lastError" to it.lastError) }
    private class Worker(val plugin: HuHoBot,val service: RemoteService){
        @Volatile var stopped=false
        @Volatile var connection: HttpURLConnection?=null
        @Volatile var lastSeen=0L
        @Volatile var lastError=""
        private val store=RemoteBackups(RemoteOperations.directory(plugin,service))
        private var credentialFingerprint=""
        private var credentials=JSONObject()
        private val temporary=java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CompletableFuture<String>?>(null)
        private val thread=Thread({run()},"HuHoBot-Remote-${service.id}").apply {isDaemon=true}
        fun mint(): java.util.concurrent.CompletableFuture<String> {
            val active=current()
            if(active==null || active.username.isBlank() || active.password.length<12)return java.util.concurrent.CompletableFuture<String>().apply {completeExceptionally(IllegalStateException("请先在本地配置临时访问用户名和至少 12 位密码"))}
            val future=java.util.concurrent.CompletableFuture<String>()
            if(!temporary.compareAndSet(null,future))return temporary.get()?:future.apply {completeExceptionally(IllegalStateException("请重试"))}
            return future
        }
        fun start(){thread.start()}
        fun close(notify: Boolean=false): Thread? {
            stopped=true;connection?.disconnect();thread.interrupt()
            if(!notify)return null
            return Thread({runCatching {request(service,JSONObject().apply {
                put("goodbye",true);put("platform",plugin.getPlatform());put("version",plugin.getPluginVersion());put("credentials",credentials);put("capabilities",emptyList<String>());put("wait_ms",0)
            })}},"HuHoBot-RemoteClose-${service.id}").apply {isDaemon=true;start()}
        }
        private fun current(): RemoteService?=RemotePolicy.load(plugin.getConfigFile()).firstOrNull {it.id==service.id&&it.key==service.key&&it.baseUrl==service.baseUrl}
        private fun run(){
            var failures=0
            while(!stopped){
                val active=current()?:break
                try{poll(active);failures=0;lastError=""}
                catch(_:InterruptedException){Thread.currentThread().interrupt();break}
                catch(_:Exception){
                    if(stopped)break
                    failures=(failures+1).coerceAtMost(6);lastError="连接未确认，等待重试"
                    try{Thread.sleep((1000L shl failures).coerceAtMost(60000L))}catch(_:InterruptedException){break}
                }
            }
        }
        private fun poll(active: RemoteService){
            val fingerprint=RemoteCrypto.sha256(active.username+"\u0000"+active.password)
            if(fingerprint!=credentialFingerprint){credentials=store.crypto.credentials(active);credentialFingerprint=fingerprint}
            val status=if(active.allows("status.sync")||active.allows("performance.sync"))RemoteOperations.status(plugin) else JSONObject()
            if(active.allows("status.sync"))status["online"]=plugin.getOnlineList().size
            if(active.allows("players.sync"))status["players"]=plugin.getOnlineList().take(200)
            if(active.allows("chat.sync"))runCatching {plugin.remoteManagementOperation("chat.read",JSONObject().apply {put("limit",30)})?.get("entries")?.let {status["chat"]=it}}
            val dataStore=RemoteDataStore(RemoteOperations.directory(plugin,active))
            val body=JSONObject().apply {
                put("protocol",2);put("platform",plugin.getPlatform());put("version",plugin.getPluginVersion());put("capabilities",active.permissions.sorted());put("snapshot",RemoteSync.select(status,active.permissions));
                if(active.allows("storage.sync"))put("storage",dataStore.report())
                if(active.allows("feedback.sync")&&dataStore.isLocal())put("publicFeedback",dataStore.publicFeedback())
                put("credentials",credentials);put("completed",store.pending());put("wait_ms",15000);put("temporary_requested",temporary.get()!=null)
            }
            val response=request(active,body)
            lastSeen=System.currentTimeMillis()
            response.getString("temporary_url")?.let {url ->
                if(url.startsWith(active.baseUrl+"/remote/"))temporary.getAndSet(null)?.complete(url)
            }
            response.getJSONArray("acknowledged")?.forEach {store.acknowledge(it.toString())}
            response.getJSONArray("tasks")?.forEach {raw ->
                if(stopped)return
                val task=raw as? JSONObject ?: return@forEach
                val id=task.getString("id").orEmpty();val delivery=task.getString("delivery").orEmpty()
                if(!id.matches(Regex("[A-Za-z0-9_-]{16,80}"))||!delivery.matches(Regex("[a-f0-9]{32}")))return@forEach
                val cached=store.receipt(id)
                if(cached!=null)return@forEach
                val result=JSONObject().apply {put("id",id);put("delivery",delivery);put("ok",false);put("error","执行结果尚未确认；为避免重复执行，重启后不会自动重放此操作")}
                store.record(id,result) // write-ahead receipt: a crash must never replay a command
                try{
                    val live=current()?:return
                    val request=store.crypto.decrypt(id,task.getJSONObject("envelope")?:throw IllegalArgumentException())
                    require(request.getString("operation")==task.getString("operation"))
                    require(request.getLongValue("expires_at")>=System.currentTimeMillis()) {"操作已过期"}
                    val output=RemoteOperations.execute(plugin,live,request.getString("operation"),request.getJSONObject("arguments")?:JSONObject())
                    val backup=output.remove("backup");if(backup!=null)result["backup"]=backup
                    result["ok"]=true;result.remove("error");result["data"]=output
                }catch(error: Exception){result["error"]=if(error is RemoteDenied)error.message else "服务器未确认操作，请核对连接与实际状态"}
                store.record(id,result)
                if(result.getBooleanValue("ok") && result.containsKey("backup"))java.io.File(store.directory,"save-recovery.json").delete()
            }
        }
        private fun request(active: RemoteService,body: JSONObject): JSONObject {
            val path="/api/remote/poll";val url=URL(active.baseUrl+path)
            val proxy=if(plugin.getProxyEnabled())Proxy(if(plugin.getProxyType().equals("socks",true))Proxy.Type.SOCKS else Proxy.Type.HTTP,InetSocketAddress(plugin.getProxyHost(),plugin.getProxyPort())) else Proxy.NO_PROXY
            val conn=url.openConnection(proxy) as HttpURLConnection;connection=conn
            try{
                conn.requestMethod="POST";conn.connectTimeout=if(body.getBooleanValue("goodbye"))1000 else 8000;conn.readTimeout=if(body.getBooleanValue("goodbye"))1000 else 25000;conn.instanceFollowRedirects=false;conn.useCaches=false;conn.doOutput=true
                val raw=body.toJSONString();val bytes=raw.toByteArray(Charsets.UTF_8);require(bytes.size<=1048576)
                val time=System.currentTimeMillis().toString();val nonce=RemoteCrypto.nonce()
                conn.setRequestProperty("Content-Type","application/json; charset=utf-8");conn.setRequestProperty("Authorization","HH-HMAC ${active.key}")
                conn.setRequestProperty("X-HH-Time",time);conn.setRequestProperty("X-HH-Nonce",nonce);conn.setRequestProperty("X-HH-Signature",RemoteCrypto.signature(active.key,"POST",path,time,nonce,raw));conn.setFixedLengthStreamingMode(bytes.size)
                conn.outputStream.use {it.write(bytes)}
                require(conn.responseCode==200) {"连接未确认"}
                val output=ByteArrayOutputStream()
                conn.inputStream.use {input->val buffer=ByteArray(8192);while(true){val n=input.read(buffer);if(n<0)break;require(output.size()+n<=1048576);output.write(buffer,0,n)}}
                return JSON.parseObject(String(output.toByteArray(),Charsets.UTF_8))
            }finally{conn.disconnect();connection=null}
        }
    }
}
