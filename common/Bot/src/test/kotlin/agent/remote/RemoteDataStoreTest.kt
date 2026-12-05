package agent.remote

import com.alibaba.fastjson.JSONArray
import com.alibaba.fastjson.JSONObject
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Executors
import kotlin.test.*

class RemoteDataStoreTest {
    private fun <T> withStore(block: (Path,RemoteDataStore,RemoteCrypto) -> T): T {
        val root=Files.createTempDirectory("remote-data-store-")
        try{return block(root,RemoteDataStore(root.toFile()),RemoteCrypto(root.toFile()))}
        finally{Files.walk(root).sorted(Comparator.reverseOrder()).forEach {Files.deleteIfExists(it)}}
    }
    private fun payload(crypto: RemoteCrypto,body: String="访客提交的私密反馈正文")=JSONObject().apply {
        put("schema",1)
        put("feedback",JSONArray().apply {add(JSONObject().apply {put("id","a".repeat(32));put("title","反馈标题");put("body",body);put("author","访客");put("state","open");put("created_at",1000L);put("updated_at",1000L)})})
        put("backups",JSONArray().apply {add(JSONObject().apply {put("id","backup_0123456789abcdef");put("created_at",1000L);put("revision",RemoteCrypto.sha256("old config"));put("ciphertext",crypto.backup("old config"))})})
        put("publicity",JSONObject().apply {put("draft",JSONObject().apply {put("name","社区服务器")});put("review","approved")})
    }
    @Test fun migrationIsPreparedEncryptedAndSourceModeChangesOnlyOnCommit()=withStore {root,store,crypto->
        val packageText=payload(crypto).toJSONString();val prepared=store.prepare(packageText,RemoteCrypto.sha256(packageText));assertFalse(store.isLocal());assertEquals(1,prepared.getIntValue("feedback"));assertEquals(1,prepared.getIntValue("backups"))
        val staged=String(Files.readAllBytes(root.resolve("public-data.prepare.enc")));assertFalse(staged.contains("私密反馈"));assertFalse(staged.contains("社区服务器"))
        assertEquals(0,store.read().getJSONArray("feedback").size);val activated=store.activate(prepared.getString("sha256"));assertTrue(store.isLocal());assertEquals("local",activated.getString("mode"));assertEquals(prepared.getString("sha256"),store.report().getString("sha256"))
        val active=String(Files.readAllBytes(root.resolve("public-data.enc")));assertFalse(active.contains("私密反馈"));assertEquals("访客提交的私密反馈正文",store.feedback(JSONObject().apply {put("id","a".repeat(32))}).getJSONObject("item").getString("body"))
    }
    @Test fun badHashMalformedRecordsAndConflictingIdsNeverReplaceCurrentData()=withStore {_,store,crypto->
        val source=payload(crypto).toJSONString();assertFails {store.prepare(source,"0".repeat(64))}
        val malformed=payload(crypto).apply {getJSONArray("feedback").getJSONObject(0).put("state","admin")}.toJSONString();assertFails {store.prepare(malformed,RemoteCrypto.sha256(malformed))}
        val good=store.prepare(source,RemoteCrypto.sha256(source));store.activate(good.getString("sha256"));val before=store.read().toJSONString()
        val conflict=payload(crypto,"内容遭到篡改").toJSONString();assertFails {store.prepare(conflict,RemoteCrypto.sha256(conflict))};assertEquals(before,store.read().toJSONString());assertTrue(store.isLocal())
    }
    @Test fun cancelRemovesOnlyMatchingPreparedPackageAndLeavesSourceAvailable()=withStore {root,store,crypto->
        val text=payload(crypto).toJSONString();val prepared=store.prepare(text,RemoteCrypto.sha256(text));assertFails {store.cancel("0".repeat(64))};assertTrue(Files.exists(root.resolve("public-data.prepare.enc")));assertTrue(store.cancel(prepared.getString("sha256")).getBooleanValue("cancelled"));assertFalse(Files.exists(root.resolve("public-data.prepare.enc")));assertFalse(store.isLocal())
    }
    @Test fun missingEncryptionKeyNeverOverwritesExistingEncryptedData()=withStore {root,store,crypto->
        val text=payload(crypto).toJSONString();val prepared=store.prepare(text,RemoteCrypto.sha256(text));store.activate(prepared.getString("sha256"));val encrypted=String(Files.readAllBytes(root.resolve("public-data.enc")));Files.delete(root.resolve("public-data-key"))
        assertFails {RemoteDataStore(root.toFile()).read()};assertEquals(encrypted,String(Files.readAllBytes(root.resolve("public-data.enc"))));assertFalse(Files.exists(root.resolve("public-data-key")))
    }
    @Test fun independentStoreInstancesSerialiseConcurrentFeedbackWrites()=withStore {root,store,crypto->
        val text=payload(crypto).toJSONString();val prepared=store.prepare(text,RemoteCrypto.sha256(text));store.activate(prepared.getString("sha256"));val second=RemoteDataStore(root.toFile());val pool=Executors.newFixedThreadPool(8)
        try{val futures=(0 until 32).map {index->pool.submit {val target=if(index%2==0)store else second;target.writeFeedback(JSONObject().apply {put("title","并发反馈 $index");put("body","这是并发写入的有效本地反馈正文。");put("author","测试")})}};futures.forEach {it.get()}}finally{pool.shutdownNow()}
        assertEquals(33,RemoteDataStore(root.toFile()).feedback().getIntValue("total"))
    }
    @Test fun ownerCanCreateUpdateListAndDeleteLocalFeedback()=withStore {_,store,crypto->
        val text=payload(crypto).toJSONString();val prepared=store.prepare(text,RemoteCrypto.sha256(text));store.activate(prepared.getString("sha256"))
        val created=store.writeFeedback(JSONObject().apply {put("title","新反馈标题");put("body","新增的有效本地反馈正文");put("author","服主")});val id=created.getJSONObject("item").getString("id")
        assertEquals(2,store.feedback().getIntValue("total"));store.writeFeedback(JSONObject().apply {put("action","update");put("id",id);put("state","conflict")});assertEquals("conflict",store.feedback(JSONObject().apply {put("id",id)}).getJSONObject("item").getString("state"));store.writeFeedback(JSONObject().apply {put("action","delete");put("id",id)});assertEquals(1,store.feedback().getIntValue("total"))
    }
}
