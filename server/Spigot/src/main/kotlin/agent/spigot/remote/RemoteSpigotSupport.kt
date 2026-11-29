package agent.spigot.remote

import agent.remote.RemoteDenied
import agent.spigot.HuHoBotSpigot
import agent.spigot.inventory.InventorySnapshot
import agent.spigot.inventory.InventoryRenderer
import com.alibaba.fastjson.JSONObject
import org.bukkit.Bukkit
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.BlockStateMeta
import java.util.UUID

/** Queries return detached snapshots. Never writes vanilla playerdata or inventories. */
object RemoteSpigotSupport {
    fun read(plugin: HuHoBotSpigot,operation: String,args: JSONObject,snapshot: (String)->InventorySnapshot?,name: (ItemStack)->String,info: (ItemStack,Int,Boolean)->String): JSONObject? = when(operation){
        "status.read" -> JSONObject().apply {
            put("online",Bukkit.getOnlinePlayers().size);put("max",Bukkit.getMaxPlayers())
            runCatching { (Bukkit.getServer().javaClass.getMethod("getTPS").invoke(Bukkit.getServer()) as? DoubleArray)?.firstOrNull()?.let {put("tps",it)} }
            runCatching { (Bukkit.getServer().javaClass.getMethod("getAverageTickTime").invoke(Bukkit.getServer()) as? Number)?.let {put("mspt",it.toDouble())} }
        }
        "players.read" -> {
            val query=args.getString("query").orEmpty().take(80);val offset=args.getIntValue("offset").coerceIn(0,1000000);val limit=(args.getIntValue("limit").takeIf {it>0}?:30).coerceAtMost(50)
            // Enumerate identities only. NBT and item snapshots are read only when opening one player.
            val matches=Bukkit.getOfflinePlayers().asSequence().filter { (it.name?:"").contains(query,true)||it.uniqueId.toString().contains(query,true) }.sortedWith(compareByDescending<org.bukkit.OfflinePlayer>{it.isOnline}.thenBy {it.name?.lowercase()?:it.uniqueId.toString()}).toList()
            JSONObject().apply {
                put("players",matches.drop(offset).take(limit).map {p->
                    val data=JSONObject();data["name"]=p.name?:p.uniqueId.toString();data["uuid"]=p.uniqueId.toString();data["online"]=p.isOnline;data["group"]=permissionGroup(p.uniqueId).ifBlank {if(p.isOp)"OP" else ""};data["lastPlayed"]=p.lastPlayed
                    p.player?.let { online -> runCatching { agent.spigot.manager.FoliaScheduler.entityFuture(plugin,online){
                        data["displayName"]=online.displayName
                        runCatching { (online.javaClass.getMethod("getPing").invoke(online) as? Number)?.toInt()?.let {data["ping"]=it} }
                    }.get(2,java.util.concurrent.TimeUnit.SECONDS) } };data
                });put("total",matches.size);put("next",(offset+limit).takeIf {it<matches.size});put("scope","all-known")
            }
        }
        "inventory.read" -> {
            val raw=args.getString("player").orEmpty();val player=runCatching {Bukkit.getOfflinePlayer(UUID.fromString(raw)).name}.getOrNull()?:raw
            if(!player.matches(Regex("[A-Za-z0-9_]{1,16}")))throw RemoteDenied(400,"请输入可解析的玩家名称")
            val data=snapshot(player)?:throw RemoteDenied(404,"没有此玩家可读取的背包记录")
            val ender=args.getString("box")=="ender";val path=args.getJSONArray("path")?.map { (it as? Number)?.toInt()?:throw RemoteDenied(400,"物品路径无效") }.orEmpty()
            if(path.size>8||path.any {it !in 0..63})throw RemoteDenied(400,"物品路径超过安全范围")
            fun item(value: ItemStack?,slot: Int): Any? {
                if(value==null||value.type.isAir||value.amount<=0)return null
                return JSONObject().apply {put("slot",slot);put("name",name(value));put("material",value.type.key.toString());put("amount",value.amount);put("icon",InventoryRenderer.managementIcon(value));put("container",contents(value).isNotEmpty())}
            }
            JSONObject().apply {
                put("player",data.playerName);put("capturedAt",data.capturedAt)
                if(path.isEmpty()){
                    fun group(label: String,items: List<ItemStack?>,offset: Int)=mapOf("label" to label,"offset" to offset,"items" to items.mapIndexed {i,v->item(v,offset+i)})
                    put("groups",if(ender)listOf(group("末影箱",data.enderChest,0)) else listOf(group("护甲（靴子 → 头盔）",data.armor.asReversed(),36),group("副手",listOf(data.offhand),40),group("背包",data.storage.drop(9),9),group("快捷栏",data.storage.take(9),0)))
                }else{
                    var current=when {ender->data.enderChest.getOrNull(path.first());path.first() in 0..35->data.storage.getOrNull(path.first());path.first() in 36..39->data.armor.getOrNull(39-path.first());path.first()==40->data.offhand;else->null}
                    for(slot in path.drop(1))current=current?.let {contents(it).getOrNull(slot)}
                    val value=current?:throw RemoteDenied(404,"该槽位没有物品")
                    put("item",(item(value,path.last()) as JSONObject).apply {put("info",info(value,path.first(),ender))})
                    put("items",contents(value).mapIndexed {i,v->item(v,i)})
                }
            }
        }
        "chat.read" -> {
            val filter=args.getString("player")?.trim()?.takeIf {it.isNotEmpty()}?.take(16)
            val result=agent.spigot.chatlog.ChatLogStore.page(filter,1,(args.getIntValue("limit").takeIf {it>0}?:50).coerceAtMost(100),500)
            JSONObject().apply {put("entries",result.entries);put("total",result.totalEntries);put("source","bounded-memory-history")}
        }
        "public-chat.write" -> {
            val text=args.getString("message")?.trim().orEmpty();if(text.isBlank()||text.length>256||text.any {it=='\r'||it=='\n'||it=='\u0000'})throw RemoteDenied(400,"消息需为 1–256 字的单行文本")
            plugin.submit(Runnable {plugin.broadcastMessage("[网页] "+text.replace(Regex("§."),""))})
            JSONObject().apply {put("accepted",true)}
        }
        "backup.changes" -> {
            val yaml=org.bukkit.configuration.file.YamlConfiguration();yaml.loadFromString(args.getString("content"))
            JSONObject().apply {yaml.getValues(true).filterValues {it !is org.bukkit.configuration.ConfigurationSection}.forEach {(k,v)->put(k,v)}}
        }
        else -> null
    }
    private fun contents(item: ItemStack): List<ItemStack?> = runCatching {
        val meta=item.itemMeta?:return@runCatching emptyList()
        if(meta is BlockStateMeta){val block=meta.blockState;if(block is org.bukkit.block.ShulkerBox)return@runCatching block.inventory.contents.toList()}
        val type=runCatching {Class.forName("org.bukkit.inventory.meta.BundleMeta")}.getOrNull()
        if(type?.isInstance(meta)==true){val values=type.getMethod("getItems").invoke(meta);return@runCatching (values as? Iterable<*>)?.map {it as? ItemStack}.orEmpty()}
        emptyList()
    }.getOrDefault(emptyList())
    private fun permissionGroup(uuid: UUID): String=runCatching {
        val provider=Class.forName("net.luckperms.api.LuckPermsProvider").getMethod("get").invoke(null)
        val manager=provider.javaClass.getMethod("getUserManager").invoke(provider)
        val user=manager.javaClass.getMethod("getUser",UUID::class.java).invoke(manager,uuid)?:return@runCatching ""
        user.javaClass.getMethod("getPrimaryGroup").invoke(user).toString()
    }.getOrDefault("")
}
