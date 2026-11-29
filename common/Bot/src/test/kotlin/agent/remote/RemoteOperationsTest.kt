package agent.remote
import kotlin.test.*
class RemoteOperationsTest {
 @Test fun tokenBudgetsAreNotCredentials(){
  val value=RemoteOperations.safeValues(mapOf("agent.max-tokens" to 4096,"agent.context.max-tokens" to 20000,"agent.api-key" to "test-only-secret","bot.secret" to 123456,"bot.secret-empty" to ""))
  assertEquals(4096,value["agent.max-tokens"])
  assertEquals(20000,value["agent.context.max-tokens"])
  assertEquals(RemoteOperations.MASK,value["agent.api-key"])
  assertEquals(RemoteOperations.MASK,value["bot.secret"])
  assertEquals("",value["bot.secret-empty"])
 }
}
