package agent.state

import kotlin.test.*

class CommandMappingStoreTest {
    private fun withMappings(alias:Map<String,String>,rename:Map<String,String>,block:()->Unit){
        CommandMappingStore.loadForTest(alias,rename)
        try{block()}finally{CommandMappingStore.loadForTest(emptyMap(),emptyMap())}
    }

    @Test
    fun mappingKeepsOriginalAndRenameDisablesIt() = withMappings(mapOf("查背包" to "背包"),mapOf("帮助" to "菜单")){
        assertEquals("查背包",CommandMappingStore.resolve("背包"),"映射新名路由到原名")
        assertEquals("查背包",CommandMappingStore.resolve("查背包"),"映射后原名仍可用")
        assertEquals("帮助",CommandMappingStore.resolve("菜单"),"切换新名路由到原名")
        assertNull(CommandMappingStore.resolve("帮助"),"被切换的原名拒绝")
        assertTrue(CommandMappingStore.isHidden("帮助"))
        assertFalse(CommandMappingStore.isHidden("查背包"))
        assertEquals("背包",CommandMappingStore.displayName("查背包"))
        assertEquals("菜单",CommandMappingStore.displayName("帮助"))
    }

    @Test
    fun fuzzyPrefixMatchesSingleAliasOnly() = withMappings(mapOf("查在线" to "在线查询"),emptyMap()){
        assertEquals("查在线",CommandMappingStore.resolve("在线"),"唯一前缀模糊命中")
        assertEquals("查在线",CommandMappingStore.resolve("在线查"))
        assertEquals("在线查询未知后缀",CommandMappingStore.resolve("在线查询未知后缀"),"完整新名以外的输入原样返回")
        assertEquals("新",CommandMappingStore.resolve("新"),"长度不足 2 不启用模糊")
    }

    @Test
    fun renameTakesPrecedenceOverAliasForSameOriginal() = withMappings(mapOf("甲" to "甲新"),mapOf("甲" to "甲切")){
        assertEquals("甲切",CommandMappingStore.displayName("甲"))
        assertEquals("甲",CommandMappingStore.resolve("甲切"))
        assertNull(CommandMappingStore.resolve("甲"))
    }
}
