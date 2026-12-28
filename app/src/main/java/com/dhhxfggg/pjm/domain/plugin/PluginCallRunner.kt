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
import java.util.concurrent.atomic.AtomicLong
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

/** 插件连续超时次数达上限，熔断器已断开（冷却期后自动半开重试） */
class PluginCircuitOpenException(
    message: String,
) : PluginCallRejectionException(message)

/** 插件当前执行线程与队列均已满（存在尚未结束的阻塞调用），拒绝无限堆积 */
class PluginBusyException(
    message: String,
) : PluginCallRejectionException(message)

/**
 * 单个原生 DEX 插件实例的有界调用执行器与熔断器。
 *
 *  - 超时或协程取消时 `Future.cancel(true)`，调用方协程立即返回、不占用宿主共享线程；
 *  - 池与队列满时抛 [PluginBusyException]，绝不无限创建线程；
 *  - 连续超时达 [maxTimeoutsBeforeTrip] 次进入 OPEN 熔断（[isTripped]）并回调 [onTripped]
 *    （主进程可在此物理杀死 `:plugin` 进程，使死循环彻底终止）；
 *  - OPEN 持续 [cooldownMs] 后进入半开，仅放行一次试探调用：成功即恢复闭合，失败再次熔断冷却。
 */
class PluginCallRunner(
    private val name: String,
    private val maxConcurrent: Int = DEFAULT_MAX_CONCURRENT,
    private val maxQueue: Int = DEFAULT_MAX_QUEUE,
    private val maxTimeoutsBeforeTrip: Int = DEFAULT_MAX_TIMEOUTS_BEFORE_TRIP,
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    private val onTripped: (() -> Unit)? = null,
) : AutoCloseable {
    private val closed = AtomicInteger(0)

    /** 0=闭合，1=熔断 OPEN，2=半开试探中 */
    private val state = AtomicInteger(0)
    private val trippedAtMs = AtomicLong(0L)
    private val consecutiveTimeouts = AtomicInteger(0)
    private val poolRef = AtomicReference<ThreadPoolExecutor>(newPool(0))
    private val poolGeneration = AtomicInteger(0)
    private val activeTasks = ConcurrentHashMap.newKeySet<FutureTask<*>>()

    val isTripped: Boolean get() = state.get() == 1 || closed.get() == 1
    val activeTaskCount: Int get() = activeTasks.size

    suspend fun call(
        method: String,
        timeoutMs: Long,
        block: () -> String,
    ): String {
        val halfOpen = enterIfAllowed()
        val task = TrackedTask(block)
        try {
            poolRef.get().execute(task)
        } catch (_: RejectedExecutionException) {
            if (halfOpen && state.compareAndSet(2, 1)) scheduleRetryCooldown()
            throw PluginBusyException("插件 $name 正忙于处理其他请求（method=$method）")
        }
        activeTasks.add(task)

        try {
            val result = withTimeoutOrNull(timeoutMs.coerceAtLeast(1L)) { awaitOnTask(task) }
            if (result == null) {
                onFailureTimeout(halfOpen)
                throw PluginCallTimeoutException("插件 $name 调用 $method 超时（${timeoutMs}ms）")
            }
            if (!halfOpen || state.compareAndSet(2, 0)) {
                consecutiveTimeouts.set(0)
            }
            return result
        } catch (e: PluginCallTimeoutException) {
            throw e
        } catch (e: Throwable) {
            if (halfOpen && state.compareAndSet(2, 1)) scheduleRetryCooldown()
            throw e
        } finally {
            if (!task.isDone) {
                activeTasks.remove(task)
                task.cancel(true)
            }
        }
    }

    private fun enterIfAllowed(): Boolean {
        if (closed.get() == 1) throw PluginCircuitOpenException("插件 $name 已关闭")
        when (state.get()) {
            0 -> return false
            1 -> {
                if (System.currentTimeMillis() - trippedAtMs.get() < cooldownMs) {
                    throw PluginCircuitOpenException("插件 $name 超时冷却中")
                }
                if (state.compareAndSet(1, 2)) {
                    rotatePool()
                    return true
                }
                throw PluginCircuitOpenException("插件 $name 正在尝试恢复")
            }
            else -> throw PluginCircuitOpenException("插件 $name 正在尝试恢复")
        }
    }

    private fun onFailureTimeout(halfOpen: Boolean) {
        if (halfOpen) {
            if (state.compareAndSet(2, 1)) {
                trippedAtMs.set(System.currentTimeMillis())
                rotatePool()
                onTripped?.invoke()
            }
            return
        }
        val count = consecutiveTimeouts.incrementAndGet()
        if (count >= maxTimeoutsBeforeTrip && state.compareAndSet(0, 1)) {
            trippedAtMs.set(System.currentTimeMillis())
            poolRef.get().shutdownNow()
            onTripped?.invoke()
        }
    }

    private fun scheduleRetryCooldown() {
        trippedAtMs.set(System.currentTimeMillis())
    }

    private fun rotatePool() {
        val next = newPool(poolGeneration.incrementAndGet())
        val old = poolRef.getAndSet(next)
        old.shutdownNow()
    }

    private fun newPool(generation: Int): ThreadPoolExecutor =
        ThreadPoolExecutor(
            maxConcurrent,
            maxConcurrent,
            30L,
            TimeUnit.SECONDS,
            ArrayBlockingQueue<Runnable>(maxQueue.coerceAtLeast(1)),
            ThreadFactory { r ->
                Thread(r, "pjm-plugin-$name-$generation-${System.nanoTime() % 1000}").apply { isDaemon = true }
            },
            ThreadPoolExecutor.AbortPolicy(),
        )

    private suspend fun awaitOnTask(task: TrackedTask): String =
        suspendCancellableCoroutine { cont ->
            @Suppress("UNCHECKED_CAST")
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

    override fun close() {
        if (closed.compareAndSet(0, 1)) {
            activeTasks.toList().forEach { it.cancel(true) }
            activeTasks.clear()
            poolRef.get().shutdownNow()
        }
    }

    companion object {
        const val DEFAULT_MAX_CONCURRENT = 2
        const val DEFAULT_MAX_QUEUE = 2
        const val DEFAULT_MAX_TIMEOUTS_BEFORE_TRIP = 2
        const val DEFAULT_COOLDOWN_MS = 30_000L
    }
}
