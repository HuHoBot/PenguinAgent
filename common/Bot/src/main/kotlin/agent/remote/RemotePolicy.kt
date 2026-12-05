package agent.remote

import agent.state.SimpleYaml
import java.io.File
import java.net.URI

/** The server's own file is the authority. Remote calls never edit this section. */
data class RemoteService(
    val id: String, val baseUrl: String, val key: String,
    val permissions: Set<String>, val configPaths: Set<String>,
    val commands: Set<String>, val username: String, val password: String
) {
    fun allows(operation: String): Boolean = operation in RemotePolicy.OPERATIONS && operation in permissions
    fun allowsPath(path: String): Boolean {
        val root=path.substringBefore('.').lowercase()
        if(root in setOf("remote-management","webui-port","webui-bind-address","webpanel") ||
            path.any { it=='/' || it=='\\' || it=='\u0000' } || path.split('.').any { it.isBlank() || it in setOf("__proto__","constructor","prototype") })return false
        return configPaths.any { it==path || (it.endsWith(".*") && path.startsWith(it.dropLast(1))) }
    }
    fun allowsCommand(command: String): Boolean {
        if(command.isBlank() || command.length>512 || command.any { it=='\n'||it=='\r'||it=='\u0000' })return false
        val name=command.trim().removePrefix("/").substringBefore(' ').lowercase()
        // Explicit names only; '*' and namespace/alias tricks are not blanket permissions.
        return name in commands && name !in setOf("*","execute","sudo","op","deop","stop","restart","reload")
    }
}
object RemotePolicy {
    val OPERATIONS=setOf("status.read","players.read","inventory.read","logs.read","chat.read","config.read","config.write","commands.execute","qq.read","qq.write","feedback.read","feedback.write","feedback.sync","storage.read","storage.write","storage.sync","backups.read","backups.restore","status.sync","players.sync","chat.sync","performance.sync","public-chat.write","ai.config.read","ai.config.write","memory.graph.read","memory.graph.write","bridge.read","bridge.cmd.write")
    fun load(file: File?): List<RemoteService> = runCatching {
        if(file==null || !file.isFile || file.length()>2L*1024*1024)return emptyList()
        // Parse only this independent, deliberately simple configuration section. Full plugin
        // configuration can contain multiline AI prompts and is parsed by its native adapter.
        val lines=file.readLines(Charsets.UTF_8)
        val starts=lines.indices.filter { lines[it].matches(Regex("^remote-management:\\s*(#.*)?$")) }
        if(starts.size!=1)return emptyList()
        val start=starts.single(); var end=start+1
        while(end<lines.size && (lines[end].isBlank() || lines[end].startsWith(" ") || lines[end].trimStart().startsWith("#")))end++
        fromMap(SimpleYaml.parse(lines.subList(start,end).joinToString("\n"))["remote-management"] as? Map<*,*> ?: emptyMap<Any,Any>())
    }.getOrDefault(emptyList())
    fun fromMap(root: Map<*,*>): List<RemoteService> {
        if(root["enabled"]!=true)return emptyList()
        val services=root["services"] as? Map<*,*> ?: return emptyList()
        return services.entries.take(4).mapNotNull { (id,value) ->
            val name=id?.toString().orEmpty(); val v=value as? Map<*,*> ?: return@mapNotNull null
            if(!name.matches(Regex("[a-z0-9_-]{1,32}")) || v["enabled"]!=true)return@mapNotNull null
            val uri=runCatching { URI(v["base-url"]?.toString().orEmpty()) }.getOrNull() ?: return@mapNotNull null
            val local=uri.host in setOf("127.0.0.1","localhost","[::1]","::1") && v["allow-loopback-http"]==true
            if(uri.host.isNullOrBlank() || uri.rawUserInfo!=null || uri.rawQuery!=null || uri.rawFragment!=null || uri.path !in listOf("","/") || (uri.scheme!="https" && !(uri.scheme=="http"&&local)))return@mapNotNull null
            val key=v["server-key"]?.toString().orEmpty()
            if(!key.matches(Regex("hk_[a-f0-9]{48}")))return@mapNotNull null
            fun strings(key: String)=(v[key] as? List<*>)?.mapNotNull { it as? String }?.toSet().orEmpty()
            val permissions=v["permissions"] as? Map<*,*> ?: emptyMap<Any,Any>()
            val granted=listOf("read","write","sync").flatMap { action ->
                (permissions[action] as? List<*>)?.mapNotNull { resource ->
                    val operation=if(action=="write" && resource=="commands")"commands.execute" else if(action=="write" && resource=="backups")"backups.restore" else "$resource.$action"
                    operation.takeIf { it in OPERATIONS }
                }.orEmpty()
            }.toSet()
            val credentials=v["temporary-login"] as? Map<*,*> ?: emptyMap<Any,Any>()
            RemoteService(name,uri.toString().trimEnd('/'),key,granted,strings("config-paths"),strings("command-allowlist").map { it.lowercase() }.toSet(),credentials["username"]?.toString().orEmpty(),credentials["password"]?.toString().orEmpty())
        }
    }
}
