package com.dhhxfggg.pjm.domain.util

import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

/**
 * 诊断日志的内存写入队列（有界）。
 *
 * ### 为什么必须设上限
 * 旧实现是无界的 [ConcurrentLinkedQueue]：高频的 I/T 日志写入速度一旦超过后台线程写盘速度
 * （慢 IO、导入期间、日志滚动时），队列会无限增长，把每条日志字符串连同堆内存越堆越大。
 * 日志只是诊断增强项，绝不能反过来成为内存压力或 OOM 的来源。
 *
 * 策略：最多保留 [MAX_PENDING] 条；满了以后**丢最旧的**，并在下一次成功落盘时补写一行
 * 「此前丢弃了 N 条」的标记，避免日志看起来像没有缺口。
 */
internal class BoundedLogQueue(
    private val capacity: Int = DEFAULT_CAPACITY,
) {
    private val queue = ConcurrentLinkedQueue<String>()
    private val size = AtomicInteger(0)
    private val dropped = AtomicInteger(0)

    /** 入队一条日志；队列已满时淘汰最旧的一条并计入丢弃数 */
    fun offer(line: String) {
        queue.add(line)
        size.incrementAndGet()
        while (size.get() > capacity) {
            if (queue.poll() == null) break
            size.decrementAndGet()
            dropped.incrementAndGet()
        }
    }

    fun isEmpty(): Boolean = queue.isEmpty()

    fun poll(): String? {
        val item = queue.poll() ?: return null
        size.decrementAndGet()
        return item
    }

    /** 自上次调用以来丢弃的条数（并清零） */
    fun drainDropped(): Int = dropped.getAndSet(0)

    fun clear() {
        queue.clear()
        size.set(0)
        dropped.set(0)
    }

    companion object {
        internal const val DEFAULT_CAPACITY = 2048
    }
}

/**
 * 日志批次拼装（纯逻辑，便于单测直接验证丢弃标记的行为）。
 *
 * @param first 本次取出的第一条
 * @param next 取后续条目的函数，取完返回 null
 * @param dropped 此前被丢弃的条数，>0 时在批次开头插入一行说明
 * @param budget 单批最多拼接的字符预算
 */
internal fun buildLogBatch(
    first: String,
    next: () -> String?,
    dropped: Int,
    budget: Int = 64 * 1024,
): String {
    val batch = StringBuilder()
    if (dropped > 0) {
        batch.append("[PjmLogger] 队列已满，此前丢弃了 ").append(dropped).append(" 条 I/T 日志\n")
    }
    batch.append(first)
    var remaining = budget
    while (remaining > 0) {
        val line = next() ?: break
        batch.append(line)
        remaining -= line.length
    }
    return batch.toString()
}

/** 上下文/内存快照文本（PjmLogger 的 E 级上下文与测试共用） */
internal fun formatMemorySnapshot(
    totalMb: Long,
    freeMb: Long,
): String = "Memory: ${totalMb - freeMb}MB / ${totalMb}MB"
