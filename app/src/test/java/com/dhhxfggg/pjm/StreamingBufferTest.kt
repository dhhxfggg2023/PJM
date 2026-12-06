package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.ui.viewmodel.StreamingBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 流式节流缓冲的契约测试。
 *
 * ### 为什么这组断言必须有
 *
 * 节流缓冲有两类失败：
 *  1. **漏字** —— 缓冲里的内容没发出去，回答少了半截；
 *  2. **重复** —— 同一段内容发了两次，回答里出现重影。
 *
 * 两类都不会崩，只会让用户看到一份**残缺或重复**的回答。
 * 这类 bug 靠肉眼很难发现（要正好赶上节流窗口），
 * 所以必须用测试钉住。
 */
class StreamingBufferTest {
    @Test
    fun emptyBuffer_hasNothingToPublish() {
        val buffer = StreamingBuffer()
        assertFalse(buffer.hasPending)
        assertFalse(buffer.shouldPublish(System.currentTimeMillis()))
    }

    @Test
    fun append_makesContentPending() {
        val buffer = StreamingBuffer()
        buffer.append("hello")
        assertTrue(buffer.hasPending)
    }

    @Test
    fun publish_returnsAccumulatedText() {
        val buffer = StreamingBuffer()
        buffer.append("你")
        buffer.append("好")
        assertEquals("你好", buffer.publish())
    }

    @Test
    fun publish_clearsPending() {
        val buffer = StreamingBuffer()
        buffer.append("abc")
        buffer.publish()
        assertFalse(buffer.hasPending)
    }

    @Test
    fun publish_isCumulativeNotIncremental() {
        // 每次发布的是**全量**，不是增量 ——
        // 界面直接用发布出来的字符串替换显示内容。
        val buffer = StreamingBuffer()
        buffer.append("你")
        buffer.publish()
        buffer.append("好")
        assertEquals("你好", buffer.publish())
    }

    @Test
    fun shouldPublish_isFalseWithinInterval() {
        val buffer = StreamingBuffer(publishIntervalMs = 1000L)
        buffer.append("x")
        val now = System.currentTimeMillis()
        // 第一次发布前 lastPublishAt = 0，所以「距上次发布」已经超过间隔 —— 会发。
        // 这里测的是「刚发过之后立刻又来内容」的情况。
        buffer.publish()
        assertFalse(buffer.shouldPublish(now))
    }

    @Test
    fun shouldPublish_isTrueAfterInterval() {
        val buffer = StreamingBuffer(publishIntervalMs = 0L)
        buffer.append("x")
        buffer.publish()
        buffer.append("y")
        assertTrue(buffer.shouldPublish(System.currentTimeMillis()))
    }

    @Test
    fun reset_clearsEverything() {
        val buffer = StreamingBuffer()
        buffer.append("前半段")
        buffer.publish()
        buffer.append("后半段")
        buffer.reset()
        assertFalse(buffer.hasPending)
        assertEquals("", buffer.current())
    }

    @Test
    fun reset_thenAppend_startsFresh() {
        // 模型要先调工具再回答时，正文要**撤掉重来** ——
        // 不撤的话两段会连成一段（前半段是「模型要先查」的前奏）。
        val buffer = StreamingBuffer()
        buffer.append("模型的前奏")
        buffer.publish()
        buffer.reset()
        buffer.append("最终回答")
        assertEquals("最终回答", buffer.publish())
    }

    @Test
    fun current_returnsFullTextIncludingUnpublished() {
        val buffer = StreamingBuffer(publishIntervalMs = 100000L)
        buffer.append("a")
        buffer.append("b")
        buffer.append("c")
        assertEquals("abc", buffer.current())
    }

    @Test
    fun concurrentAppend_doesNotLoseText() {
        // 追加发生在 OkHttp 的读线程上，最后一次冲刷在主线程上 ——
        // 两个线程碰同一个缓冲不加锁会漏字。
        val buffer = StreamingBuffer()
        val threads = 4
        val perThread = 250
        val start = java.util.concurrent.CountDownLatch(1)
        val done = java.util.concurrent.CountDownLatch(threads)
        repeat(threads) {
            Thread {
                start.await()
                repeat(perThread) { buffer.append("x") }
                done.countDown()
            }.start()
        }
        start.countDown()
        done.await()
        assertEquals(threads * perThread, buffer.current().length)
    }
}
