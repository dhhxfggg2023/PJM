package com.dhhxfggg.pjm.domain.plugin.ipc

import java.io.IOException

/**
 * 跨进程 IPC 载荷的传输编码（S23）。
 *
 * Binder 单次事务缓冲上限约 1 MB，大 prompt/大输出直接放进 AIDL String 会抛 TransactionTooLargeException。
 * 旧实现把超限载荷写进主进程 cacheDir 的临时文件并把绝对路径交给对端读；隔离进程（isolatedProcess）
 * 没有应用 UID，读不到该目录。现在改为纯内存分片协议：
 * - 主进程 → 隔离进程：发送 `chunk:<长度>` 引用，隔离进程通过 [ArgsSource.readChunk] 回调按 offset 拉取；
 * - 隔离进程 → 主进程：结果登记在 [RemoteResultChunks]，发送 `res:<token>:<长度>` 引用，主进程分片拉取后 release。
 */
object RemoteIpcPayload {
    const val INLINE_LIMIT_BYTES = 512 * 1024
    const val CHUNK_CHARS = 128 * 1024
    private const val CHUNK_PREFIX = "chunk:"
    private const val RESULT_PREFIX = "res:"

    /** 主进程侧发给隔离进程的参数载荷来源（内存中，无文件）。 */
    interface ArgsSource {
        fun length(): Int

        fun readChunk(
            offset: Int,
            maxChars: Int,
        ): String
    }

    /** 隔离进程回读主进程结果时使用的回调（由主进程 Binder 实现）。 */
    interface ResultReader {
        fun readResultChunk(
            token: String,
            offset: Int,
            maxChars: Int,
        ): String

        fun releaseResult(token: String)
    }

    private class StringArgsSource(
        private val text: String,
    ) : ArgsSource {
        override fun length(): Int = text.length

        override fun readChunk(
            offset: Int,
            maxChars: Int,
        ): String {
            if (offset < 0 || offset >= text.length) return ""
            var end = minOf(text.length, offset + maxChars)
            if (end < text.length && end > offset && Character.isHighSurrogate(text[end - 1])) end--
            return text.substring(offset, end)
        }
    }

    fun newArgsSource(text: String): ArgsSource = StringArgsSource(text)

    /** 小载荷内联原文；超过 [INLINE_LIMIT_BYTES] 返回 `chunk:<长度>` 引用。绝不落盘。 */
    fun refForTransport(text: String): String {
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.size <= INLINE_LIMIT_BYTES) return text
        return CHUNK_PREFIX + text.length
    }

    fun isChunkedRef(value: String): Boolean = value.startsWith(CHUNK_PREFIX)

    /** 解析主进程发来的参数载荷：内联原文原样返回；chunk 引用必须经 [ArgsSource] 分片拼回并校验长度。 */
    fun resolveArgs(
        payload: String,
        source: ArgsSource?,
    ): String {
        if (!isChunkedRef(payload)) {
            if (payload.startsWith("file:")) throw SecurityException("不再支持基于文件的 IPC 载荷")
            return payload
        }
        val expected = payload.removePrefix(CHUNK_PREFIX).toIntOrNull()?.takeIf { it > 0 } ?: throw SecurityException("IPC 分片引用格式非法")
        val src = source ?: throw SecurityException("缺少 IPC 载荷来源")
        if (src.length() != expected) throw IOException("IPC 载荷长度不一致：期望 $expected，实际 ${src.length()}")
        val sb = StringBuilder(expected)
        while (sb.length < expected) {
            val chunk = src.readChunk(sb.length, CHUNK_CHARS)
            if (chunk.isEmpty()) throw IOException("IPC 载荷提前结束：已读 ${sb.length}/$expected")
            sb.append(chunk)
        }
        if (sb.length != expected) throw IOException("IPC 载荷长度不一致：期望 $expected，实际 ${sb.length}")
        return sb.toString()
    }

    /** 远端结果引用：token 由 [RemoteResultChunks.store] 生成，长度用于上限校验。 */
    fun resultRef(
        token: String,
        length: Int,
    ): String = RESULT_PREFIX + token + ":" + length

    fun isResultRef(value: String): Boolean = value.startsWith(RESULT_PREFIX)

    fun resultToken(ref: String): String = ref.removePrefix(RESULT_PREFIX).substringBefore(':')

    fun resultLength(ref: String): Int = ref.removePrefix(RESULT_PREFIX).substringAfter(':').toIntOrNull() ?: -1

    /** 解析远端返回载荷：内联原文原样返回；res 引用分片读回（先校验长度，再拼接），finally 释放 token。 */
    fun resolveResult(
        payload: String,
        reader: ResultReader?,
    ): String {
        if (!isResultRef(payload)) {
            if (payload.startsWith("file:")) throw SecurityException("不再支持基于文件的 IPC 结果")
            return payload
        }
        val token = resultToken(payload)
        val expected = resultLength(payload)
        val r = reader ?: throw SecurityException("缺少远端结果读取器")
        if (token.isEmpty() || expected < 0) throw SecurityException("远端结果引用格式非法")
        try {
            val sb = StringBuilder(expected)
            while (sb.length < expected) {
                val chunk = r.readResultChunk(token, sb.length, CHUNK_CHARS)
                if (chunk.isEmpty()) throw IOException("远端结果提前结束：已读 ${sb.length}/$expected")
                sb.append(chunk)
            }
            if (sb.length != expected) throw IOException("远端结果长度不一致：期望 $expected，实际 ${sb.length}")
            return sb.toString()
        } finally {
            r.releaseResult(token)
        }
    }
}
