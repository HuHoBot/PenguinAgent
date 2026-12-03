package agent.remote

import com.alibaba.fastjson.JSON
import com.alibaba.fastjson.JSONArray
import com.alibaba.fastjson.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Encrypted server-local owner data; source files remain untouched until an explicit commit. */
class RemoteDataStore(private val directory: File) {
    private val active=File(directory,"public-data.enc")
    private val staged=File(directory,"public-data.prepare.enc")
    private val mode=File(directory,"storage-mode")
    private val keyFile=File(directory,"public-data-key")
    private val lock=locks.computeIfAbsent(directory.canonicalFile.path){Any()}
    companion object { private val locks=java.util.concurrent.ConcurrentHashMap<String,Any>() }
    fun isLocal(): Boolean=mode.isFile&&runCatching {mode.readText().trim()=="local"}.getOrDefault(false)
    private fun empty()=JSONObject().apply {put("schema",1);put("feedback",JSONArray());put("backups",JSONArray());put("publicity",JSONObject())}
    private fun key(): ByteArray {
        directory.mkdirs()
        if(!keyFile.isFile){require(!active.exists()&&!staged.exists()) {"本地数据密钥缺失，拒绝覆盖或重建现有数据"};val bytes=ByteArray(32).also(SecureRandom()::nextBytes);RemoteCrypto.atomic(keyFile,RemoteCrypto.b64(bytes));runCatching {Files.setPosixFilePermissions(keyFile.toPath(),java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"))}}
        return RemoteCrypto.unb64(keyFile.readText().trim()).also {require(it.size==32)}
    }
    private fun seal(text: String): String {
        require(text.toByteArray(Charsets.UTF_8).size<=2*1024*1024)
        val iv=ByteArray(12).also(SecureRandom()::nextBytes);val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,SecretKeySpec(key(),"AES"),GCMParameterSpec(128,iv));cipher.updateAAD("HuHoBot-public-data-v1".toByteArray())
        return "v1:${RemoteCrypto.b64(iv)}:${RemoteCrypto.b64(cipher.doFinal(text.toByteArray(Charsets.UTF_8)))}"
    }
    private fun open(text: String): String {
        val parts=text.split(':');require(parts.size==3&&parts[0]=="v1")
        val iv=RemoteCrypto.unb64(parts[1]);require(iv.size==12)
        val cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.DECRYPT_MODE,SecretKeySpec(key(),"AES"),GCMParameterSpec(128,iv));cipher.updateAAD("HuHoBot-public-data-v1".toByteArray())
        return String(cipher.doFinal(RemoteCrypto.unb64(parts[2])),Charsets.UTF_8).also {require(it.toByteArray().size<=2*1024*1024)}
    }
    private fun atomic(file: File,text: String){
        file.parentFile?.mkdirs();val temp=Files.createTempFile(file.parentFile.toPath(),file.name,".tmp")
        try{runCatching {Files.setPosixFilePermissions(temp,java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"))};Files.write(temp,text.toByteArray(Charsets.UTF_8));try{Files.move(temp,file.toPath(),StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE)}catch(_:java.nio.file.AtomicMoveNotSupportedException){Files.move(temp,file.toPath(),StandardCopyOption.REPLACE_EXISTING)}}finally{Files.deleteIfExists(temp)}
    }
    private fun readFile(file: File): JSONObject=if(!file.isFile)empty() else JSON.parseObject(open(file.readText(Charsets.UTF_8))).also {require(it.getIntValue("schema")==1)}
    fun read(): JSONObject=synchronized(lock){readFile(active)}
    fun prepare(packageJson: String,expectedHash: String): JSONObject=synchronized(lock){
        require(!isLocal()) {"本地存储已经启用；拒绝覆盖当前本地数据"}
        require(packageJson.toByteArray(Charsets.UTF_8).size in 2..900_000) {"迁移包超过安全上限"}
        require(expectedHash.matches(Regex("[a-f0-9]{64}"))&&RemoteCrypto.sha256(packageJson)==expectedHash) {"迁移包校验失败"}
        val incoming=JSON.parseObject(packageJson);require(incoming.getIntValue("schema")==1)
        val feedback=incoming.getJSONArray("feedback")?:JSONArray();val backups=incoming.getJSONArray("backups")?:JSONArray()
        require(feedback.size<=10000&&backups.size<=2)
        feedback.forEach {raw->val row=raw as? JSONObject?:error("反馈记录格式无效");require(row.getString("id")?.matches(Regex("[a-f0-9]{32}"))==true);require(row.getString("title").orEmpty().length in 3..100);require(row.getString("body").orEmpty().length in 10..8000);require(row.getString("state") in setOf("open","resolved","conflict"))}
        backups.forEach {raw->val row=raw as? JSONObject?:error("备份记录格式无效");require(row.getString("id")?.matches(Regex("[A-Za-z0-9_-]{16,80}"))==true);val restored=RemoteCrypto(directory).restore(row.getString("ciphertext"));require(RemoteCrypto.sha256(restored)==row.getString("revision")) {"配置备份校验失败"}}
        val prior=readFile(active);val priorFeedback=prior.getJSONArray("feedback")?:JSONArray();val byId=linkedMapOf<String,JSONObject>()
        priorFeedback.filterIsInstance<JSONObject>().forEach {byId[it.getString("id")]=it}
        feedback.filterIsInstance<JSONObject>().forEach {incoming->val old=byId[incoming.getString("id")];require(old==null||old.toJSONString()==incoming.toJSONString()) {"同一反馈标识内容不一致"};byId.putIfAbsent(incoming.getString("id"),incoming)}
        require(byId.size<=10000) {"迁移后的反馈数量超过安全上限，源数据保持不变"}
        val combined=JSONObject().apply {
            put("schema",1);put("feedback",JSONArray().apply {addAll(byId.values.sortedByDescending {it.getLongValue("created_at")})})
            val backupMap=((prior.getJSONArray("backups")?:JSONArray())+backups).associateBy {(it as JSONObject).getString("id")}
            put("backups",JSONArray().apply {addAll(backupMap.values.sortedByDescending {(it as JSONObject).getLongValue("created_at")}.take(2))})
            val publication=JSONObject();publication.putAll(prior.getJSONObject("publicity")?:JSONObject());publication.putAll(incoming.getJSONObject("publicity")?:JSONObject());put("publicity",publication)
            put("migrationSourceSha256",expectedHash)
        }
        val serialized=combined.toJSONString();require(serialized.toByteArray(Charsets.UTF_8).size<=2*1024*1024) {"合并后的本地数据超过存储上限，源数据保持不变"};val digest=RemoteCrypto.sha256(serialized);atomic(staged,seal(serialized))
        JSONObject().apply {put("ok",true);put("sourceSha256",expectedHash);put("sha256",digest);put("feedback",combined.getJSONArray("feedback").size);put("backups",combined.getJSONArray("backups").size);put("bytes",combined.toJSONString().toByteArray().size)}
    }
    fun activate(expectedHash: String): JSONObject=synchronized(lock){
        require(!isLocal()) {"本地存储已经启用"};require(staged.isFile) {"没有待提交的迁移"}
        val value=readFile(staged);val text=value.toJSONString();require(RemoteCrypto.sha256(text)==expectedHash) {"已暂存数据校验失败"}
        atomic(active,staged.readText(Charsets.UTF_8));atomic(mode,"local\n");staged.delete()
        JSONObject().apply {put("ok",true);put("mode","local");put("sourceSha256",value.getString("migrationSourceSha256")?:"");put("sha256",expectedHash);put("feedback",value.getJSONArray("feedback").size);put("backups",value.getJSONArray("backups").size)}
    }
    fun cancel(expectedHash: String): JSONObject=synchronized(lock){
        if(staged.isFile){val pending=readFile(staged);require(RemoteCrypto.sha256(pending.toJSONString())==expectedHash) {"待取消迁移校验不匹配"};staged.delete()}
        JSONObject().apply {put("ok",true);put("cancelled",true)}
    }
    fun report(): JSONObject=synchronized(lock){
        val data=readFile(active)
        val publicity=data.getJSONObject("publicity")?:JSONObject();val approved=publicity.getJSONObject("approved")?:JSONObject()
        JSONObject().apply {
            put("mode",if(isLocal())"local" else "cloud");put("sha256",RemoteCrypto.sha256(data.toJSONString()));put("feedbackCount",data.getJSONArray("feedback")?.size?:0);put("backupCount",data.getJSONArray("backups")?.size?:0)
            if(approved.getBooleanValue("enabled"))put("publicity",JSONObject().apply {for(key in listOf("enabled","name","summary","address","category","tags","mainTags","markdown","html","icon","banner","background","showOnline","showPerformance","showPlayers","showChat","feedbackEnabled"))approved[key]?.let {put(key,it)} })
        }
    }
    fun publicFeedback(): JSONArray=synchronized(lock){val all=readFile(active).getJSONArray("feedback")?:JSONArray();JSONArray().apply {addAll(all.filterIsInstance<JSONObject>().sortedByDescending {it.getLongValue("created_at")}.take(20))}}
    fun backupEntries(): List<JSONObject> = synchronized(lock){(readFile(active).getJSONArray("backups")?:JSONArray()).filterIsInstance<JSONObject>().sortedByDescending {it.getLongValue("created_at")}.take(2)}
    fun commitBackup(backup: JSONObject){synchronized(lock){require(isLocal());val data=readFile(active);val list=(data.getJSONArray("backups")?:JSONArray()).filterIsInstance<JSONObject>().toMutableList();list.removeAll {it.getString("id")==backup.getString("id")};list.add(JSONObject().apply {put("id",backup.getString("id"));put("created_at",backup.getLongValue("at"));put("revision",backup.getString("revision"));put("ciphertext",backup.getString("ciphertext"))});data["backups"]=JSONArray().apply {addAll(list.sortedByDescending {it.getLongValue("created_at")}.take(2))};atomic(active,seal(data.toJSONString()))}}
    fun feedback(query: JSONObject=JSONObject()): JSONObject=synchronized(lock){
        val all=readFile(active).getJSONArray("feedback")?:JSONArray();val id=query.getString("id")
        if(!id.isNullOrBlank()){val item=all.filterIsInstance<JSONObject>().firstOrNull {it.getString("id")==id}?:return@synchronized JSONObject().apply {put("ok",false);put("error","反馈不存在")};return@synchronized JSONObject().apply {put("ok",true);put("item",item)} }
        val offset=query.getIntValue("offset").coerceIn(0,10000);val limit=(query.getIntValue("limit").takeIf {it>0}?:30).coerceAtMost(50);val items=all.filterIsInstance<JSONObject>().sortedByDescending {it.getLongValue("created_at")};JSONObject().apply {put("ok",true);put("total",items.size);put("items",items.drop(offset).take(limit));put("next",(offset+limit).takeIf {it<items.size})}
    }
    fun writeFeedback(args: JSONObject): JSONObject = synchronized(lock) {
        require(isLocal()) { "服务器本地存储尚未启用" }
        val data = readFile(active)
        val all = data.getJSONArray("feedback") ?: JSONArray()
        val action = args.getString("action") ?: "create"
        when (action) {
            "create" -> {
                require(all.size < 10000) { "反馈数量已达服务器本地维护上限" }
                val title = args.getString("title")?.trim().orEmpty()
                val body = args.getString("body")?.trim().orEmpty()
                val author = args.getString("author")?.trim().orEmpty().ifBlank { "访客" }
                require(title.length in 3..100 && body.length in 10..8000 && author.length in 1..32)
                val id = RemoteCrypto.nonce()
                val now = System.currentTimeMillis()
                val item = JSONObject().apply {
                    put("id", id); put("title", title); put("body", body); put("author", author)
                    put("state", "open"); put("created_at", now); put("updated_at", now)
                }
                all.add(item); data["feedback"] = all
                atomic(active, seal(data.toJSONString()))
                JSONObject().apply { put("ok", true); put("item", item) }
            }
            "update", "delete" -> {
                val id = args.getString("id") ?: error("反馈标识缺失")
                val current = all.filterIsInstance<JSONObject>().firstOrNull { it.getString("id") == id }
                    ?: error("反馈不存在")
                if (action == "delete") {
                    all.remove(current); data["feedback"] = all
                } else {
                    val comment = args.getString("comment")
                    val state = args.getString("state")
                    require(state != null || comment != null) { "缺少要更新的字段" }
                    if (state != null) {
                        require(state in setOf("open", "resolved", "conflict"))
                        current["state"] = state
                    }
                    if (comment != null) {
                        require(comment.length in 0..500) { "评论最长 500 字" }
                        if (comment.isBlank()) current.remove("comment") else current["comment"] = comment
                    }
                    current["updated_at"] = System.currentTimeMillis()
                }
                atomic(active, seal(data.toJSONString()))
                JSONObject().apply { put("ok", true); put("item", current) }
            }
            else -> error("不支持的反馈操作")
        }
    }
    fun savePublicity(value: JSONObject,revision: Int): JSONObject=synchronized(lock){
        require(isLocal()) {"服务器本地存储尚未启用"};val data=readFile(active);require(data.getIntValue("publicityRevision")==revision) {"宣传草稿已变化，请刷新后重试"};data["publicity"]=value;data["publicityRevision"]=revision+1;atomic(active,seal(data.toJSONString()));JSONObject().apply {put("ok",true);put("revision",revision+1);put("publicity",value)}
    }
}
