package agent.remote

import com.alibaba.fastjson.JSON
import com.alibaba.fastjson.JSONArray
import com.alibaba.fastjson.JSONObject
import java.io.File

/** Two successful pre-save snapshots; receipt cache is separate and bounded. */
class RemoteBackups(val directory: File) {
    val crypto=RemoteCrypto(directory)
    private val history=File(directory,"backups.json")
    fun local(): Boolean=RemoteDataStore(directory).isLocal()
    fun prepare(text: String): JSONObject=JSONObject().apply {
        put("id",RemoteCrypto.nonce());put("at",System.currentTimeMillis());put("revision",RemoteCrypto.sha256(text));put("ciphertext",crypto.backup(text))
    }
    @Synchronized fun commit(backup: JSONObject){
        if(local()){RemoteDataStore(directory).commitBackup(backup);return}
        val backups=read().toMutableList();backups.removeAll { it.getString("id")==backup.getString("id") };backups.add(backup)
        RemoteCrypto.atomic(history,JSON.toJSONString(backups.takeLast(2)))
    }
    @Synchronized fun read(): List<JSONObject> {
        if(local())return RemoteDataStore(directory).backupEntries().map {entry->JSONObject().apply {put("id",entry.getString("id"));put("at",entry.getLongValue("created_at"));put("revision",entry.getString("revision"));put("ciphertext",entry.getString("ciphertext"))}}
        if(!history.isFile)return emptyList();require(history.length()<=1600000)
        return JSON.parseArray(history.readText(Charsets.UTF_8)).mapNotNull { it as? JSONObject }.takeLast(2)
    }
    fun metadata(): List<Map<String,Any?>> = read().asReversed().map { mapOf("id" to it.getString("id"),"created_at" to it.getLongValue("at"),"revision" to it.getString("revision")) }
    fun receipt(id: String): JSONObject? {
        require(id.matches(Regex("[A-Za-z0-9_-]{16,80}")))
        val file=File(directory,"receipts/$id.json")
        if(!file.isFile)return null;require(file.length()<=786432)
        return JSON.parseObject(file.readText(Charsets.UTF_8))
    }
    @Synchronized fun record(id: String,result: JSONObject){
        require(id.matches(Regex("[A-Za-z0-9_-]{16,80}")))
        val target=File(directory,"receipts/$id.json")
        val text=result.toJSONString();require(text.toByteArray(Charsets.UTF_8).size<=786432)
        RemoteCrypto.atomic(target,text)
        val files=target.parentFile.listFiles()?.filter { it.isFile&&it.extension=="json" }?.sortedByDescending { it.lastModified() }.orEmpty()
        var size=0L
        files.forEachIndexed { index,file -> size+=file.length();if(index>=16||size>2L*1024*1024)file.delete() }
    }
    fun acknowledge(id: String){if(id.matches(Regex("[A-Za-z0-9_-]{16,80}")))File(directory,"receipts/$id.json").delete()}
    fun pending(): List<JSONObject> {
        var budget=850000
        return File(directory,"receipts").listFiles()?.filter {it.isFile&&it.extension=="json"}?.sortedBy {it.lastModified()}?.take(16)?.mapNotNull {file->
            if(file.length()>budget)return@mapNotNull null
            runCatching {JSON.parseObject(file.readText(Charsets.UTF_8)).also {budget-=file.length().toInt()}}.getOrNull()
        }?.take(4).orEmpty()
    }
}
