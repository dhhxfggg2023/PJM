package com.dhhxfggg.pjm.domain.plugin.ipc

import java.util.UUID

/**
 * 远端（隔离进程）大结果的只读分片缓存：Binder 事务上限约 1MB，大输出按 token + offset 分片拉取。
 * 有界（最多 [maxEntries] 个结果，超出淘汰最旧），主进程读完调用 release 立即释放，避免内存被撑爆。
 */
class RemoteResultChunks(
    private val maxEntries: Int = 4,
) {
    private class Entry(
        val text: String,
    )

    private val lock = Any()
    private val entries = LinkedHashMap<String, Entry>()

    fun store(text: String): String {
        val token = UUID.randomUUID().toString()
        synchronized(lock) {
            entries[token] = Entry(text)
            while (entries.size > maxEntries) {
                val oldest = entries.entries.iterator()
                oldest.next()
                oldest.remove()
            }
        }
        return token
    }

    fun lengthOrNull(token: String): Int? = synchronized(lock) { entries[token]?.text?.length }

    /** 从 offset 起最多返回 maxChars 个 UTF-16 字符，不拆代理对；未知 token 返回 null。 */
    fun read(
        token: String,
        offset: Int,
        maxChars: Int,
    ): String? {
        val text = synchronized(lock) { entries[token]?.text } ?: return null
        if (offset < 0) return null
        if (offset >= text.length || maxChars <= 0) return ""
        var end = minOf(text.length, offset + maxChars)
        // 不在高代理后切分，保证每一片都是可独立编码的完整字符串
        if (end < text.length && end > offset && Character.isHighSurrogate(text[end - 1])) end--
        return text.substring(offset, end)
    }

    fun release(token: String) {
        synchronized(lock) { entries.remove(token) }
    }
}
