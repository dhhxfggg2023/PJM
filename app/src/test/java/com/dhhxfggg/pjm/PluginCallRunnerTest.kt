package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.plugin.PluginBusyException
import com.dhhxfggg.pjm.domain.plugin.PluginCallRunner
import com.dhhxfggg.pjm.domain.plugin.PluginCallTimeoutException
import com.dhhxfggg.pjm.domain.plugin.PluginCircuitOpenException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.measureTimeMillis

/** 插件调用执行器：超时掐断、熔断不再无限堆死循环线程、队列背压拒绝、协程取消传播 */
class PluginCallRunnerTest {
    private val runners = mutableListOf<PluginCallRunner>()

    private fun runner(
        maxConcurrent: Int = 2,
        maxQueue: Int = 2,
        maxTimeoutsBeforeTrip: Int = 2,
    ): PluginCallRunner =
        PluginCallRunner(
            name = "test",
            maxConcurrent = maxConcurrent,
            maxQueue = maxQueue,
            maxTimeoutsBeforeTrip = maxTimeoutsBeforeTrip,
        ).also { runners += it }

    @After
    fun tearDown() {
        runners.forEach { it.close() }
    }

    @Test
    fun normalCallsRunAndReturnResults() =
        runBlocking {
            val r = runner()
            assertEquals("ok-1", r.call("auth.status", 1_000L) { "ok-1" })
            assertEquals("ok-2", r.call("models.fetch", 1_000L) { "ok-2" })
            assertEquals(0, r.activeTaskCount)
        }

    @Test
    fun stuckUninterruptibleCallTimesOutAndReturnsPromptly() =
        runBlocking {
            val r = runner(maxTimeoutsBeforeTrip = 5)
            val stopFlag = AtomicBoolean(false)
            var elapsed = 0L
            val result =
                runCatching {
                    elapsed =
                        measureTimeMillis {
                            r.call("chat.stream", timeoutMs = 120L) {
                                while (!stopFlag.get()) Thread.sleep(30)
                                ""
                            }
                        }
                }
            stopFlag.set(true)
            assertTrue("超时后调用应抛出 PluginCallTimeoutException，实际 $result", result.exceptionOrNull() is PluginCallTimeoutException)
            assertTrue("超时必须在合理时间内返回（实际 ${elapsed}ms）", elapsed < 2_000L)
            assertEquals("healthy", r.call("auth.status", 500L) { "healthy" })
        }

    @Test
    fun repeatedTimeoutsTripCircuitBreakerAndBlockFurtherCalls() =
        runBlocking {
            val r = runner(maxConcurrent = 1, maxQueue = 1, maxTimeoutsBeforeTrip = 2)
            val stopFlag = AtomicBoolean(false)
            val hang: () -> String = {
                while (!stopFlag.get()) Thread.sleep(50)
                ""
            }
            repeat(2) {
                val res = runCatching { r.call("chat.stream", 80L, hang) }
                assertTrue(res.exceptionOrNull() is PluginCallTimeoutException)
                delay(20)
            }
            assertTrue("连续超时后熔断器必须断开", r.isTripped)
            stopFlag.set(true)
            val callsBefore = AtomicInteger(0)
            val after =
                runCatching {
                    r.call("auth.status", 1_000L) {
                        callsBefore.incrementAndGet()
                        "should-not-run"
                    }
                }
            assertTrue(after.exceptionOrNull() is PluginCircuitOpenException)
            assertEquals("熔断后绝不能再调用坏插件", 0, callsBefore.get())
        }

    @Test
    fun boundedQueueRejectsExcessConcurrentCallsInsteadOfCreatingThreads() =
        runBlocking {
            val r = runner(maxConcurrent = 1, maxQueue = 1, maxTimeoutsBeforeTrip = 10)
            val gate = CountDownLatch(1)
            val a =
                async {
                    runCatching {
                        r.call("auth.status", 5_000L) {
                            gate.await(2, TimeUnit.SECONDS)
                            "a"
                        }
                    }
                }
            delay(30)
            val b =
                async {
                    runCatching {
                        r.call("auth.status", 5_000L) {
                            gate.await(2, TimeUnit.SECONDS)
                            "b"
                        }
                    }
                }
            delay(30)
            val c = runCatching { r.call("auth.status", 5_000L) { "c" } }
            assertTrue("线程与队列都满时必须立即拒绝而不是无限开线程或堆积", c.exceptionOrNull() is PluginBusyException)
            gate.countDown()
            assertEquals("a", a.await().getOrNull())
            assertEquals("b", b.await().getOrNull())
        }

    @Test
    fun coroutineCancellationCancelsUnderlyingFuture() =
        runBlocking {
            val r = runner()
            val started = CountDownLatch(1)
            val interrupted = CountDownLatch(1)
            val job =
                async(kotlinx.coroutines.Dispatchers.Default) {
                    r.call("models.fetch", timeoutMs = 10_000L) {
                        started.countDown()
                        try {
                            Thread.sleep(8_000L)
                            "done"
                        } catch (e: InterruptedException) {
                            interrupted.countDown()
                            throw e
                        }
                    }
                }
            assertTrue(started.await(1, TimeUnit.SECONDS))
            job.cancelAndJoin()
            assertTrue("协程取消必须 cancel(true) 底层插件任务以唤醒阻塞线程", interrupted.await(1, TimeUnit.SECONDS))
        }
}
