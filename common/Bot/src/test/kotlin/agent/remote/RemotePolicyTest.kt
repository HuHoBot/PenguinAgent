package agent.remote
import kotlin.test.*
import java.io.File

class RemotePolicyTest {
    private fun service(extra: Map<String,Any?> = emptyMap()): RemoteService {
        val value=mapOf("enabled" to true,"base-url" to "https://site.example","server-key" to ("hk_"+"ab".repeat(24)),"permissions" to mapOf("read" to listOf("status"),"write" to listOf("config","commands"),"sync" to emptyList<String>()),"config-paths" to listOf("bot.name","agent.*","remote-management.*"),"command-allowlist" to listOf("say","list","execute","stop"))+extra
        return RemotePolicy.fromMap(mapOf("enabled" to true,"services" to mapOf("primary" to value))).single()
    }
    @Test fun ownerIsAuthority(){
        assertTrue(RemotePolicy.fromMap(emptyMap<Any,Any>()).isEmpty())
        val s=service();assertTrue(s.allows("status.read"));assertFalse(s.allows("status.sync"));assertFalse(s.allows("inventory.read"));assertFalse(s.allows("unknown.read"))
    }
    @Test fun noSelfElevation(){
        val s=service();assertTrue(s.allowsPath("bot.name"));assertTrue(s.allowsPath("agent.system-prompt"));assertFalse(s.allowsPath("bot.secret"));assertFalse(s.allowsPath("remote-management.services.primary.permissions.read"));assertFalse(s.allowsPath("agent.__proto__.anything"));assertFalse(s.allowsPath("webpanel.base-url"))
    }
    @Test fun commandsAreExplicitAndSingleLine(){
        val s=service();assertTrue(s.allowsCommand("say hello"));assertTrue(s.allowsCommand("list"));assertFalse(s.allowsCommand("list\nop test"));assertFalse(s.allowsCommand("minecraft:say hello"));assertFalse(s.allowsCommand("execute run op test"));assertFalse(s.allowsCommand("stop"))
    }
    @Test fun transportFailsClosed(){
        for(url in listOf("http://site.example","https://user:pass@site.example","https://site.example/path","https://site.example/?token=1"))assertFails { service(mapOf("base-url" to url)) }
    }
    @Test fun readsOnlySeparateConfigSection(){
        val file=File.createTempFile("remote-policy", ".yml")
        try{file.writeText("agent:\n  system-prompt: |\n    Arbitrary multiline text\nremote-management:\n  enabled: true\n  services:\n    primary:\n      enabled: true\n      base-url: https://site.example\n      server-key: hk_${"ab".repeat(24)}\n      permissions:\n        read: [status]\n        write: []\n        sync: []\nwebpanel:\n  base-url: https://unchanged.example\n");assertEquals(1,RemotePolicy.load(file).size)}finally{file.delete()}
    }
}
