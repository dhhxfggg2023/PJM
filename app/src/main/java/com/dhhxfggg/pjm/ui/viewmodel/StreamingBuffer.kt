package com.dhhxfggg.pjm.ui.viewmodel

/**
 * 流式文本的**节流缓冲**。
 *
 * ### 为什么需要它
 * 模型每来一个 token 都会回调一次。50 token/秒的话，一秒就是 50 次状态变更，
 * 每次变更都会触发重组 —— 整屏的消息列表重算一遍。
 * 实测过：不做节流时，长回答的滚动会明显发涩。
 *
 * ### 为什么是 50ms
 * 50ms = 20 帧/秒，比人眼能察觉的流畅度（60fps）低一点，
 * 但**远**高于阅读速度。代价是文本看起来「一格一格」地出来，
 * 收益是重组次数降到 1/20。50ms 是这两者的平衡点。
 *
 * ### 为什么用 StringBuilder 而不是字符串拼接
 * 每次 `streaming = streaming + delta` 都会复制整个字符串 ——
 * 1000 个 token 的回答，累计复制量是 50 万字符。
 * 用 [StringBuilder] 追加是 O(1)。
 *
 * ### 为什么加锁
 * 追加发生在 **OkHttp 的读线程**上（`onDelta` 回调），
 * 而最后一次冲刷发生在 **主线程**上（协程收尾）。
 * 两个线程碰同一个缓冲不加锁会漏字或读到半截内容。
 */
class StreamingBuffer(
    /** 发布间隔，毫秒 */
    private val publishIntervalMs: Long = DEFAULT_PUBLISH_INTERVAL_MS,
) {
    private val lock = Any()
    private val builder = StringBuilder()

    /** 上次发布的时刻 */
    private var lastPublishAt = 0L

    /** 已发布出去的文本长度（发布时才知道要不要截断） */
    private var publishedLength = 0

    /** 追加一段增量 */
    fun append(delta: String) {
        synchronized(lock) {
            builder.append(delta)
        }
    }

    /** 清空（模型要先调工具再回答时，撤掉上一段正文） */
    fun reset() {
        synchronized(lock) {
            builder.setLength(0)
            publishedLength = 0
            lastPublishAt = 0L
        }
    }

    /**
     * 是否到了该发布的时刻。
     *
     * @param now 当前时刻（毫秒）
     */
    fun shouldPublish(now: Long): Boolean =
        synchronized(lock) {
            if (builder.length == publishedLength) return false
            now - lastPublishAt >= publishIntervalMs
        }

    /**
     * 发布当前内容。
     *
     * @return 要显示的文本
     */
    fun publish(): String =
        synchronized(lock) {
            lastPublishAt = System.currentTimeMillis()
            publishedLength = builder.length
            builder.toString()
        }

    /** 当前缓冲里的完整文本（结束时用） */
    fun current(): String = synchronized(lock) { builder.toString() }

    /** 是否已经攒到了要发布的内容 */
    val hasPending: Boolean get() = synchronized(lock) { builder.length > publishedLength }

    companion object {
        /**
         * 发布间隔：**约 12 帧/秒**。
         *
         * ### 为什么从 50ms（20 帧/秒）改慢
         * 每发布一次都要把**整段已生成文本**重新做一遍 Markdown 解析 + Compose 排版。
         * 输出越长，单次开销越大 —— 实测聊天页在生成过程中出现「5 秒内 25 次慢帧、
         * 最慢 233ms」，也就是**几乎每一帧都在掉**。
         *
         * 人眼对「文字逐字出现」的流畅感判断阈值远低于 20fps：
         * 12fps 的追加看起来同样是连续打字，而排版次数少掉近一半。
         * 这不是省性能的偷懒 —— 生成结束后会 `flushStreaming()` 一次性发全量，
         * 最终文本一个字都不会少。
         */
        const val DEFAULT_PUBLISH_INTERVAL_MS = 85L
    }
}
