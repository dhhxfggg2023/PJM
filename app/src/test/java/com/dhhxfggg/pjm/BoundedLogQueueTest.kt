package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.util.BoundedLogQueue
import com.dhhxfggg.pjm.domain.util.buildLogBatch
import com.dhhxfggg.pjm.domain.util.formatMemorySnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 诊断日志有界队列的回归测试。
 *
 * 旧实现是无界 ConcurrentLinkedQueue：高频 I/T 日志写入速度超过后台写盘时队列无限涨，
 * 日志从诊断增强项变成 OOM 来源。新实现封顶后丢最旧日志，并在批次开头标记丢弃条数。
 */
class BoundedLogQueueTest {
    @Test
    fun queueKeepsAtMostCapacityAndDropsOldestFirst() {
        val queue = BoundedLogQueue(capacity = 3)
        queue.offer("a")
        queue.offer("b")
        queue.offer("c")
        queue.offer("d")
        assertEquals("容量已满时再入队必须淘汰最旧一条", 1, queue.drainDropped())
        // a 被淘汰，留下的应是 b、c、d
        assertEquals("b", queue.poll())
        assertEquals("c", queue.poll())
        assertEquals("最新入队的 d 必须保留到队尾", "d", queue.poll())
        assertNull(queue.poll())
        assertTrue(queue.isEmpty())
    }

    @Test
    fun droppingManyCountsEveryEvictedLine() {
        val queue = BoundedLogQueue(capacity = 2)
        (1..10).forEach { queue.offer("l$it") }
        assertEquals("丢掉的条数必须准确，不能少报", 8, queue.drainDropped())
        assertEquals("l9", queue.poll())
        assertEquals("l10", queue.poll())
        // drainDropped 读后清零，不会在下一批重复提示
        assertEquals(0, queue.drainDropped())
    }

    @Test
    fun pollDecrementsOccupancySoQueueKeepsAccepting() {
        val queue = BoundedLogQueue(capacity = 2)
        queue.offer("a")
        queue.poll()
        queue.offer("b")
        queue.offer("c")
        assertEquals("取出后队列有空位，不应再丢第一条", 0, queue.drainDropped())
        assertEquals("b", queue.poll())
        assertEquals("c", queue.poll())
    }

    @Test
    fun buildLogBatchPrependsDropMarkerOnlyWhenLinesWereLost() {
        val lines = ArrayDeque(listOf("one\n", "two\n"))
        val batch = buildLogBatch("first\n", { lines.removeFirstOrNull() }, dropped = 5)
        assertTrue("有丢弃时批次开头必须说明丢了多少条，实际：$batch", batch.startsWith("[PjmLogger] 队列已满，此前丢弃了 5 条"))
        assertTrue(batch.contains("first\n"))
        assertTrue(batch.contains("two\n"))

        val clean = buildLogBatch("only\n", { null }, dropped = 0)
        assertFalse("没有丢弃时不应插入标记", clean.contains("丢弃"))
        assertEquals("only\n", clean)
    }

    @Test
    fun batchRespectsCharacterBudget() {
        val remaining = ArrayDeque(listOf("xx", "yy", "zz"))
        // budget=2：first 之后只容得下 xx，预算归零即停止，不能把剩下的全塞进一批
        val batch = buildLogBatch("start\n", { remaining.removeFirstOrNull() }, dropped = 0, budget = 2)
        assertTrue(batch.startsWith("start\nxx"))
        assertFalse("预算用尽后不应继续拼接", batch.contains("yy"))
    }

    @Test
    fun memorySnapshotReportsUsedOutOfTotal() {
        assertEquals("Memory: 30MB / 100MB", formatMemorySnapshot(totalMb = 100, freeMb = 70))
    }

    @Test
    fun warningLogsAreBatchedNotSyncedPerLine() {
        // 批量导入中每个失败条目/警告都会打 W，若每条都 fd.sync 就成了新的同步 IO 热点。
        // 源码级守卫：W 必须走异步队列，只有 E 保留同步落盘（崩溃处理器不能丢）。
        val source = java.io.File("src/main/java/com/dhhxfggg/pjm/domain/util/PjmLogger.kt").readText(Charsets.UTF_8)
        assertTrue(
            "W/E 不得再每条同步 fsync 落盘",
            !source.contains("\"W\", \"E\" -> writeToDisk(businessLogFile"),
        )
        assertTrue(
            "W 必须和 I/T 一样进入批量队列",
            source.contains("\"W\", \"I\", \"T\" -> pendingLines.offer(logLine)"),
        )
        assertTrue(
            "E 级仍必须同步落盘（崩溃处理器依赖它）",
            source.contains("\"E\" -> writeToDisk(businessLogFile, logLine, isCritical = true)"),
        )
    }
}
