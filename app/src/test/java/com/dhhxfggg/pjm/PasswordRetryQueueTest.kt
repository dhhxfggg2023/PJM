package com.dhhxfggg.pjm

import android.net.Uri
import com.dhhxfggg.pjm.domain.util.PasswordRetryQueue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 批量加密包的密码队列回归测试。
 *
 * 缺陷背景：入库引擎对每个加密包各发一次 PasswordRequired，旧实现用单个字段保存待办，
 * 第二个事件覆盖第一个 —— 弹框写的是文件 A，用户输完密码重试的却是 B，A 被静默丢弃。
 *
 * 运行环境：Uri.parse 在纯 JVM 下是未实现的桩（RuntimeException: not mocked），
 * 必须跑在 Robolectric 上才能用真实的 android.net.Uri。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PasswordRetryQueueTest {
    private fun uri(id: String) = Uri.parse("content://test/$id")

    @Test
    fun firstEnqueueAsksForDialog() {
        val q = PasswordRetryQueue()
        assertTrue("第一个加密包必须立刻弹框", q.enqueue(uri("a"), "a.zip"))
        assertEquals(1, q.size)
        assertEquals("a.zip", q.peek()?.fileName)
    }

    @Test
    fun secondEnqueueDoesNotStealDialog() {
        val q = PasswordRetryQueue()
        assertTrue(q.enqueue(uri("a"), "a.zip"))
        assertFalse("同一时刻只能有一个密码框，第二个文件排队等待", q.enqueue(uri("b"), "b.zip"))
        assertEquals(2, q.size)
        assertEquals("队首必须仍是第一个文件，否则用户会被问错文件", "a.zip", q.peek()?.fileName)
    }

    @Test
    fun takeForRetryReturnsHeadInOrder() {
        val q = PasswordRetryQueue()
        q.enqueue(uri("a"), "a.zip")
        q.enqueue(uri("b"), "b.zip")
        assertEquals("a.zip", q.takeForRetry()?.fileName)
        assertEquals("b.zip", q.takeForRetry()?.fileName)
        assertNull("队列空了就不该再重试", q.takeForRetry())
    }

    @Test
    fun duplicateUriIsQueuedOnce() {
        val q = PasswordRetryQueue()
        q.enqueue(uri("a"), "a.zip")
        q.takeForRetry()
        // 重试失败会再次报告需要密码，不能因此再排一次，否则用户会为同一文件反复输入
        q.enqueue(uri("a"), "a.zip")
        assertEquals(1, q.size)
    }

    @Test
    fun cancelDropsCurrentAndKeepsRemaining() {
        val q = PasswordRetryQueue()
        q.enqueue(uri("a"), "a.zip")
        q.enqueue(uri("b"), "b.zip")
        assertTrue("取消后还有别的加密包，应当接着提示", q.cancelCurrent())
        assertEquals("b.zip", q.peek()?.fileName)
        assertFalse("取消最后一个后不该再弹框", q.cancelCurrent())
        assertEquals(0, q.size)
    }

    @Test
    fun retryAfterCancelReopensDialog() {
        val q = PasswordRetryQueue()
        q.enqueue(uri("a"), "a.zip")
        q.cancelCurrent()
        assertTrue("上一轮已结束，新文件必须能重新弹框", q.enqueue(uri("c"), "c.zip"))
    }

    @Test
    fun skippedCountAccumulatesAcrossCancelsAndMixedRetryUntilDrained() {
        val q = PasswordRetryQueue()
        q.enqueue(uri("a"), "a.zip")
        q.enqueue(uri("b"), "b.zip")
        q.enqueue(uri("c"), "c.zip")
        assertTrue(q.cancelCurrent()) // 放弃 a
        assertEquals(2, q.size)
        assertEquals("b.zip", q.takeForRetry()?.fileName)
        assertFalse("b 已提交密码、c 仍排队，取消 c 时队列已空不再弹框", q.cancelCurrent()) // 放弃 c
        assertEquals("先取消 a、提交 b 密码、再取消 c：累计放弃 2 个", 2, q.drainSkippedCount())
        assertEquals("取走后清零，不重复提示", 0, q.drainSkippedCount())
    }
}
