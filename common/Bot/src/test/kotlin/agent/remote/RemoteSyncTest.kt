package agent.remote
import com.alibaba.fastjson.JSONObject
import kotlin.test.*
class RemoteSyncTest {
 private fun raw()=JSONObject().apply {put("online",2);put("max",20);put("uptime",1000);put("tps",20.0);put("memoryUsed",100);put("players",listOf("ExamplePlayer"));put("chat",listOf(mapOf("name" to "ExamplePlayer","message" to "hello")));put("unexpected-secret","must-not-send")}
 @Test fun statusDoesNotImplicitlyGrantPerformanceOrPrivateSync(){
  val sent=RemoteSync.select(raw(),setOf("status.sync"));assertEquals(setOf("online","max","uptime"),sent.keys)
 }
 @Test fun performanceDoesNotImplicitlyGrantStatusOrPlayerSync(){
  val sent=RemoteSync.select(raw(),setOf("performance.sync"));assertEquals(setOf("tps","memoryUsed"),sent.keys)
 }
 @Test fun noPermissionsProduceNoBusinessData(){assertTrue(RemoteSync.select(raw(),emptySet()).isEmpty())}
 @Test fun authorisedMessagesAreBoundedReadableText(){
  val sent=RemoteSync.select(raw(),setOf("chat.sync"));assertEquals(listOf("ExamplePlayer: hello"),sent.getJSONArray("chat").toList());assertFalse(sent.containsKey("players"))
 }
}
