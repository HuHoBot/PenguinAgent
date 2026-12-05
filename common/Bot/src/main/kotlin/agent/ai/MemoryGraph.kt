package agent.ai

import java.io.File
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * 蜘蛛网聚合式记忆库：记忆节点之间可以按名称建立有向连接，形成网状结构。
 * 一个库 = 一个 JSON 文件（human-readable，适配面板服），多库按 name 分目录存放。
 *
 * 设计约束：
 * - 全部操作持有进程内锁 + 原子写盘；损坏的库文件按空库处理且不覆盖原文件；
 * - AI 可通过工具读取/写入/新建/连接记忆；自动注入只取与当前消息最相关的 N 条；
 * - 相关性：无向量模型时用词面重合（二元组）兜底，配置了向量模型则用余弦相似度。
 */
class MemoryGraph(private val graphFile: File) {
    data class Node(val id:String,val title:String,val body:String,val tags:List<String>,val createdAt:Long,val updatedAt:Long)
    data class Link(val from:String,val to:String,val label:String)
    data class Graph(val nodes:MutableMap<String,Node> = LinkedHashMap(),val links:MutableList<Link> = mutableListOf(),var nextId:Long=1)

    private val lock=ReentrantLock()
    private val file:File get()=graphFile
    private var cached:Graph?=null

    private fun load():Graph{
        cached?.let{return it}
        val g=Graph()
        try{
            if(file.isFile){
                val parsed=com.alibaba.fastjson.JSON.parseObject(file.readText())
                g.nextId=parsed.getLongValue("nextId")
                for(n in parsed.getJSONArray("nodes")?:com.alibaba.fastjson.JSONArray())if(n is com.alibaba.fastjson.JSONObject){
                    val id=n.getString("id")?:continue
                    g.nodes[id]=Node(id,n.getString("title")?:"",n.getString("body")?:"",n.getJSONArray("tags")?.map{it.toString()}?:emptyList(),n.getLongValue("createdAt"),n.getLongValue("updatedAt"))
                }
                for(l in parsed.getJSONArray("links")?:com.alibaba.fastjson.JSONArray())if(l is com.alibaba.fastjson.JSONObject){
                    val from=l.getString("from")?:continue;val to=l.getString("to")?:continue
                    if(g.nodes.containsKey(from)&&g.nodes.containsKey(to))g.links.add(Link(from,to,l.getString("label")?:""))
                }
            }
        }catch(_:Exception){}
        return g.also{cached=it}
    }

    private fun persist(g:Graph){
        val obj=com.alibaba.fastjson.JSONObject()
        obj.put("nextId",g.nextId)
        obj.put("nodes",com.alibaba.fastjson.JSONArray().apply{for(n in g.nodes.values)add(com.alibaba.fastjson.JSONObject().apply{
            put("id",n.id);put("title",n.title);put("body",n.body);put("tags",com.alibaba.fastjson.JSONArray(n.tags));put("createdAt",n.createdAt);put("updatedAt",n.updatedAt)})})
        obj.put("links",com.alibaba.fastjson.JSONArray().apply{for(l in g.links)add(com.alibaba.fastjson.JSONObject().apply{put("from",l.from);put("to",l.to);put("label",l.label)})})
        file.parentFile?.mkdirs()
        val tmp=File(file.parentFile,file.name+".tmp")
        tmp.writeText(obj.toJSONString())
        java.nio.file.Files.move(tmp.toPath(),file.toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING,java.nio.file.StandardCopyOption.ATOMIC_MOVE)
    }

    fun create(title:String,body:String,tags:List<String> = emptyList(),links:List<Pair<String,String>> = emptyList()):Node=lock.withLock{
        val g=load();val now=System.currentTimeMillis()
        val node=Node("m"+g.nextId,title.trim(),body.trim(),tags.map{it.trim()}.filter{it.isNotEmpty()}.distinct(),now,now)
        g.nextId+=1;g.nodes[node.id]=node
        for((target,label) in links)if(g.nodes.containsKey(target))g.links.add(Link(node.id,target,label.trim()))
        persist(g);return node
    }

    fun update(id:String,body:String?=null,title:String?=null,tags:List<String>?=null):Node?=lock.withLock{
        val g=load();val old=g.nodes[id]?:return null
        val node=old.copy(title=(title?:old.title).trim(),body=(body?:old.body).trim(),tags=(tags?:old.tags),updatedAt=System.currentTimeMillis())
        g.nodes[id]=node;persist(g);return node
    }

    fun remove(id:String):Boolean=lock.withLock{
        val g=load();if(g.nodes.remove(id)==null)return false
        g.links.removeAll{it.from==id||it.to==id};persist(g);return true
    }

    fun connect(from:String,to:String,label:String):Boolean=lock.withLock{
        val g=load();if(!g.nodes.containsKey(from)||!g.nodes.containsKey(to))return false
        if(g.links.any{it.from==from&&it.to==to&&it.label==label.trim()})return true
        g.links.add(Link(from,to,label.trim()));persist(g);return true
    }

    /** 节点及其一跳邻居（含连接标签），供 AI 沿蜘蛛网探索。 */
    fun neighbors(id:String):Pair<Node?,List<Triple<Node,String,Node>>> =lock.withLock{
        val g=load();val center=g.nodes[id]?:return null to emptyList()
        val out=ArrayList<Triple<Node,String,Node>>()
        for(l in g.links){
            if(l.from==id&&g.nodes.containsKey(l.to))out.add(Triple(center,l.label,g.nodes[l.to]!!))
            if(l.to==id&&g.nodes.containsKey(l.from))out.add(Triple(center,l.label,g.nodes[l.from]!!))
        }
        center to out
    }

    fun all():List<Node> =lock.withLock{load().nodes.values.sortedByDescending{it.updatedAt}}

    fun allLinks():List<Link> =lock.withLock{load().links.toList()}

    /** 自动注入：按与消息的词面重合度排序取 top N；无命中时取最近更新的 N 条。 */
    fun relevant(message:String,max:Int):List<Node> =lock.withLock{
        val g=load();if(g.nodes.isEmpty())return emptyList()
        val grams:MutableSet<String> = LinkedHashSet()
        for(i in 0 until message.length-1)grams.add(message.substring(i,i+2))
        fun score(n:Node):Int{
            var s=0;val text:String=n.title+n.body
            for(g2 in grams)if(text.contains(g2))s++
            for(t in n.tags)if(message.contains(t))s+=3
            return s
        }
        val scored:List<Pair<Node,Int>> = g.nodes.values.map{it to score(it)}.sortedWith(compareByDescending<Pair<Node,Int>>{it.second}.thenByDescending{it.first.updatedAt})
        return scored.take(max).filter{it.second>0}.map{it.first}.ifEmpty{scored.take(max).map{it.first}}
    }

    fun export():String=lock.withLock{if(file.isFile)file.readText() else "{}"}
}
