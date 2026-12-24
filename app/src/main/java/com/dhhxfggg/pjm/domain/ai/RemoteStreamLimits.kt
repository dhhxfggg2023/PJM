package com.dhhxfggg.pjm.domain.ai

/** 流式硬上限的纯判定与拼接工具，供 RemoteAiProvider 的 SSE 回调调用。 */
internal object RemoteStreamLimits {
    const val MAX_STREAM_CHARS = 2_000_000
    const val MAX_TOOL_ARGUMENTS_CHARS = 256_000
    const val MAX_TOOL_CALLS_PER_STREAM = 256
    const val MAX_STREAM_DURATION_MS = 15 * 60 * 1000L
    const val MAX_MALFORMED_CHUNKS = 5

    /** 正文追加并返回是否触顶；触顶只保留剩余额度内的字符。 */
    fun appendBounded(
        target: StringBuilder,
        delta: String,
        onDelta: (String) -> Unit,
    ): Boolean {
        val room = (MAX_STREAM_CHARS - target.length).coerceAtLeast(0)
        val part = delta.take(room)
        target.append(part)
        if (part.isNotEmpty()) onDelta(part)
        return delta.length > room
    }

    /** 工具参数分片追加并返回是否触顶。 */
    fun appendToolArgs(
        target: StringBuilder,
        delta: String,
    ): Boolean {
        val room = (MAX_TOOL_ARGUMENTS_CHARS - target.length).coerceAtLeast(0)
        target.append(delta.take(room))
        return delta.length > room
    }
}
