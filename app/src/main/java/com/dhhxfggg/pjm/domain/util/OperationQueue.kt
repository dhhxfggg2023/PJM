package com.dhhxfggg.pjm.domain.util

/**
 * 同一 taskId 的 FIFO 待执行队列。
 *
 * 与 [CabinetTasks.tryBeginOperation] 的原子占位配合：
 * - 占位失败（已有任务在跑）→ [enqueue] 把新请求排到队尾，不弹「稍后再试」；
 * - 任务结束释放占位后 → [takeNext] 取出队首执行；
 *   若此时又有新请求占位成功，它通过 [takeNext] 拿到更早排队的任务先执行，
 *   保证严格 FIFO，不会插队。
 */
internal class OperationQueue {
    private val pending = LinkedHashMap<String, ArrayDeque<() -> Unit>>()

    @Synchronized
    fun enqueue(
        taskId: String,
        body: () -> Unit,
    ): Boolean {
        pending.getOrPut(taskId) { ArrayDeque() }.addLast(body)
        return true
    }

    /** 已占位成功时调用：若队列里有更早排队的请求，先执行它并返回 true */
    @Synchronized
    fun takeNextIfAny(taskId: String): (() -> Unit)? {
        val waiting = pending[taskId] ?: return null
        val next = waiting.removeFirstOrNull()
        if (waiting.isEmpty()) pending.remove(taskId)
        return next
    }

    @Synchronized
    fun pendingCount(taskId: String): Int = pending[taskId]?.size ?: 0

    @Synchronized
    fun clear() = pending.clear()
}
