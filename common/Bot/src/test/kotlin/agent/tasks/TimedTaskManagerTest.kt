package agent.tasks

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TimedTaskManagerTest {
    @Test
    fun removingOneTaskKeepsTheOthersPersisted() {
        val dir = java.nio.file.Files.createTempDirectory("huhobot-timed-task-test").toFile()
        TimedTaskManager.configure(dir)
        try {
            TimedTaskManager.upsert(TimedTaskManager.Task("A", null, 60, "", "msgA", ""))
            TimedTaskManager.upsert(TimedTaskManager.Task("B", null, 60, "", "msgB", ""))
            assertEquals(setOf("A", "B"), TimedTaskManager.all().map { it.name }.toSet())

            assertTrue(TimedTaskManager.remove("A"))
            assertEquals(listOf("B"), TimedTaskManager.all().map { it.name })

            // 关键回归点：删除后重新加载，剩余任务必须仍然可读
            TimedTaskManager.reload()
            assertEquals(listOf("B"), TimedTaskManager.all().map { it.name })
        } finally {
            TimedTaskManager.stop()
            dir.deleteRecursively()
        }
    }
}
