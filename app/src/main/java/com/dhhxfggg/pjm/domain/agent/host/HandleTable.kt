package com.dhhxfggg.pjm.domain.agent.host

/**
 * 一次插件求值生命周期内的大对象句柄表（M4 §6.1）。
 *
 * 大响应体、工作区文件、资源柜正文只以句柄 ID 回到 JS，脚本拿到的是一枚短引用；
 * 求值结束（或 [releaseAll]）立即统一释放。同时限制句柄数量与总字节，防止脚本用
 * 多次小调用把宿主内存撑爆，也防止把几 MB 的 HTML 反复穿过 pjm.__call 撑爆 QuickJS。
 */
internal class HandleTable(
    private val maxHandles: Int = DEFAULT_MAX_HANDLES,
    private val maxTotalBytes: Long = DEFAULT_MAX_TOTAL_BYTES,
) {
    class Entry(
        val id: String,
        val prefix: String,
        val bytes: ByteArray,
        val summary: String,
    ) {
        val size: Int get() = bytes.size

        fun text(): String = bytes.toString(Charsets.UTF_8)
    }

    sealed interface PutResult {
        data class Ok(
            val id: String,
        ) : PutResult

        data class Rejected(
            val reason: String,
        ) : PutResult
    }

    private val entries = LinkedHashMap<String, Entry>()
    private var sequence = 0
    private var totalBytes = 0L

    val size: Int get() = entries.size

    val bytes: Long get() = totalBytes

    fun put(
        prefix: String,
        data: ByteArray,
        summary: String = "",
    ): PutResult {
        if (!PREFIX_PATTERN.matches(prefix)) return PutResult.Rejected("句柄类型非法：" + prefix.take(16))
        if (entries.size >= maxHandles) return PutResult.Rejected("句柄数量已达上限（" + maxHandles + " 个）")
        if (data.size.toLong() > maxTotalBytes || totalBytes + data.size > maxTotalBytes) {
            return PutResult.Rejected("句柄总字节超过上限（" + maxTotalBytes + " 字节）")
        }
        val id = prefix + "_" + (++sequence)
        entries[id] = Entry(id = id, prefix = prefix, bytes = data, summary = summary.take(MAX_SUMMARY_CHARS))
        totalBytes += data.size
        return PutResult.Ok(id)
    }

    fun get(id: String): Entry? {
        if (!ID_PATTERN.matches(id)) return null
        return entries[id]
    }

    fun text(id: String): String? = get(id)?.text()

    fun remove(id: String): Boolean {
        val removed = entries.remove(id) ?: return false
        totalBytes -= removed.size
        return true
    }

    fun releaseAll() {
        entries.clear()
        totalBytes = 0L
        sequence = 0
    }

    companion object {
        const val DEFAULT_MAX_HANDLES: Int = 64
        const val DEFAULT_MAX_TOTAL_BYTES: Long = 32L * 1024 * 1024
        const val MAX_SUMMARY_CHARS: Int = 200

        private val PREFIX_PATTERN = Regex("^[a-z]{2,6}$")
        private val ID_PATTERN = Regex("^[a-z]{2,6}_[0-9]{1,9}$")
    }
}
