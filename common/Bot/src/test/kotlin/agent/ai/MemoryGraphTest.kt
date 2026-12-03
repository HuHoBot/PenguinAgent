package agent.ai

import java.io.File
import java.nio.file.Files
import kotlin.test.*

class MemoryGraphTest {
    private fun newStore():File=Files.createTempDirectory("memgraph").toFile()

    @Test
    fun createConnectAndReloadPersistAcrossInstances() {
        val dir=newStore()
        val a=MemoryGraph(File(dir,"memory.json"))
        val root=a.create("服务器风格","本群偏好简洁中文回复。",listOf("风格"))
        val child=a.create("禁用词","不要使用军事化比喻。",listOf("风格"),links=listOf(root.id to "延伸"))
        val neighbors=a.neighbors(root.id).second
        assertEquals(1,neighbors.size)
        assertEquals("延伸",neighbors[0].second)
        assertEquals(child.id,neighbors[0].third.id)
        // 新实例读取同一文件，节点与连接都在
        val b=MemoryGraph(File(dir,"memory.json"))
        assertEquals(2,b.all().size)
        assertEquals(1,b.neighbors(child.id).second.size)
    }

    @Test
    fun updateRemoveAndLinkValidation() {
        val g=MemoryGraph(File(newStore(),"memory.json"))
        val n1=g.create("甲","内容一")
        val n2=g.create("乙","内容二")
        assertNull(g.update("不存在",body="x"))
        assertEquals("内容一改",g.update(n1.id,body="内容一改")?.body)
        assertTrue(g.connect(n1.id,n2.id,"关联"))
        assertTrue(g.connect(n1.id,n2.id,"关联"),"重复连接幂等")
        assertFalse(g.connect(n1.id,"m999","幽灵"))
        assertTrue(g.remove(n2.id))
        assertTrue(g.neighbors(n1.id).second.isEmpty(),"删除节点时顺带清空连接")
        assertFalse(g.remove(n2.id))
    }

    @Test
    fun relevantRanksByTokenOverlapAndTagsWeight() {
        val g=MemoryGraph(File(newStore(),"memory.json"))
        g.create("蛋糕配方","做蛋糕需要鸡蛋和面粉。",listOf("烘焙"))
        g.create("服务器规则","不要在群里发广告。",listOf("规则"))
        g.create("无关记忆","今天天气不错。")
        val hit=g.relevant("蛋糕怎么做好吃",2)
        assertEquals("蛋糕配方",hit.first().title)
        // 标签命中权重更高
        val tagHit=g.relevant("烘焙相关的问题",2)
        assertEquals("蛋糕配方",tagHit.first().title)
        // 完全无关的查询回落到最近更新
        val fallback=g.relevant("量子力学讲义",3)
        assertEquals(3,fallback.size)
    }

    @Test
    fun corruptFileIsTreatedAsEmptyAndNotOverwrittenUntilWrite() {
        val dir=newStore()
        File(dir,"memory.json").writeText("{ 这不是 JSON ")
        val g=MemoryGraph(File(dir,"memory.json"))
        assertEquals(0,g.all().size,"损坏文件按空库处理")
        val n=g.create("重建","损坏后第一条新记忆")
        assertEquals(1,g.all().size)
        assertTrue(File(dir,"memory.json").readText().contains(n.id),"写回后文件恢复可用")
    }
}
