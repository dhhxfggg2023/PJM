package com.dhhxfggg.pjm.domain.plugin

import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** 插件调用超时/熔断/背压拒绝：界面按资源 id 本地化，不把英文技术栈直接抛给用户 */
sealed class PluginCallRejectionException(
    message: String,
) : Exception(message)

/** 插件调用超过墙钟预算仍未返回 */
class PluginCallTimeoutException(
    message: String,
) : PluginCallRejectionException(message)

/** 插件连续超时次数达上限，熔断器已断开，拒绝继续调用坏实例 */
class PluginCircuitOpenException(
    message: String,
) : PluginCallRejectionException(message)

/** 插件当前执行线程与队列均已满（存在尚未结束的阻塞调用），拒绝无限堆积 */
class PluginBusyException(
    message: String,
) : PluginCallRejectionException(message)

/**
 * 单个原生 DEX 插件实例的有界调用执行器。
 *
 * `instance.call` 是同步阻塞调用，死循环且不响应中断的插件无法用普通协程取消停下。
 * 这里按**插件实例隔离**小线程池（默认 2 线程 + 有界队列）：
 *  - 超时或协程取消时 `Future.cancel(true)`，调用方协程立即返回、不阻塞共享 IO 线程；
 *  - 池与队列都满时抛 [PluginBusyException]，绝不无限创建新线程；
 *  - 连续超时达 [maxTimeoutsBeforeTrip] 次触发熔断，后续调用立即失败（[isTripped]）；
 *  - 用 [FutureTask.done] 在完成时唤醒挂起协程，零轮询、零额外线程。
 */
class PluginCallRunner(
    private val name: String,
    maxConcurrent: Int = DEFAULT_MAX_CONCURRENT,
    maxQueue: Int = DEFAULT_MAX_QUEUE,
    private val maxTimeoutsBeforeTrip: Int = DEFAULT_MAX_TIMEOUTS_BEFORE_TRIP,
) : AutoCloseable {
    private val closed = AtomicInteger(0)
    private val tripped = AtomicInteger(0)
    private val consecutiveTimeouts = AtomicInteger(0)
    private val threadCounter = AtomicInteger(0)
    private val pool: ThreadPoolExecutor
    private val activeTasks = ConcurrentHashMap.newKeySet<FutureTask<*>>()

    val isTripped: Boolean get() = tripped.get() == 1 || closed.get() == 1

    /** 当前仍在执行队列/线程中的任务数（诊断与测试用） */
    val activeTaskCount: Int get() = activeTasks.size

    init {
        require(maxConcurrent >= 1) { "maxConcurrent must be >= 1" }
        require(maxTimeoutsBeforeTrip >= 1) { "maxTimeoutsBeforeTrip must be >= 1" }
        pool =
            ThreadPoolExecutor(
                maxConcurrent,
                maxConcurrent,
                30L,
                TimeUnit.SECONDS,
                ArrayBlockingQueue<Runnable>(maxQueue.coerceAtLeast(1)),
                ThreadFactory { r ->
                    Thread(r, "pjm-plugin-$name-${threadCounter.incrementAndGet()}").apply { isDaemon = true }
                },
                ThreadPoolExecutor.AbortPolicy(),
            )
    }

    suspend fun call(
        method: String,
        timeoutMs: Long,
        block: () -> String,
    ): String {
        checkOpen()
        val task = TrackedTask(block)
        try {
            pool.execute(task)
        } catch (_: RejectedExecutionException) {
            throw PluginBusyException("插件 $name 正忙于处理其他请求（method=$method）")
        }
        activeTasks.add(task)

        var shouldCancel = false
        try {
            val result =
                withTimeoutOrNull(timeoutMs.coerceAtLeast(1L)) {
                    awaitOnTask(task)
                }
            if (result == null) {
                shouldCancel = true
                onTimeout()
                throw PluginCallTimeoutException("插件 $name 调用 $method 超时（${timeoutMs}ms）")
            }
            consecutiveTimeouts.set(0)
            return result
        } catch (e: Throwable) {
            if (e !is PluginCallTimeoutException) shouldCancel = true
            throw e
        } finally {
            if (shouldCancel || !task.isDone) {
                activeTasks.remove(task)
                task.cancel(true)
            }
        }
    }

    private suspend fun awaitOnTask(task: TrackedTask): String =
        suspendCancellableCoroutine { cont ->
            task.continuation.set(cont as CancellableContinuation<Any?>)
            cont.invokeOnCancellation {
                activeTasks.remove(task)
                task.cancel(true)
            }
            if (task.isDone) completeContinuation(task)
        }

    private fun completeContinuation(task: TrackedTask) {
        val cont = task.continuation.getAndSet(null) ?: return
        try {
            cont.resume(task.get())
        } catch (e: CancellationException) {
            cont.cancel()
        } catch (e: ExecutionException) {
            val cause = e.cause ?: e
            cont.resumeWithException(if (cause is Exception) cause else RuntimeException(cause))
        } catch (e: Exception) {
            cont.resumeWithException(e)
        }
    }

    private inner class TrackedTask(
        block: () -> String,
    ) : FutureTask<String>(block) {
        val continuation = AtomicReference<CancellableContinuation<Any?>?>(null)

        override fun done() {
            activeTasks.remove(this)
            completeContinuation(this)
        }
    }

    private fun onTimeout() {
        val count = consecutiveTimeouts.incrementAndGet()
        if (count >= maxTimeoutsBeforeTrip && tripped.compareAndSet(0, 1)) {
            pool.shutdownNow()
        }
    }

    private fun checkOpen() {
        if (closed.get() == 1 || tripped.get() == 1) {
            throw PluginCircuitOpenException("插件 $name 已停止接收新调用")
        }
    }

    override fun close() {
        if (closed.compareAndSet(0, 1)) {
            activeTasks.toList().forEach { it.cancel(true) }
            activeTasks.clear()
            pool.shutdownNow()
        }
    }

    companion object {
        const val DEFAULT_MAX_CONCURRENT = 2
        const val DEFAULT_MAX_QUEUE = 2
        const val DEFAULT_MAX_TIMEOUTS_BEFORE_TRIP = 2
    }
}
