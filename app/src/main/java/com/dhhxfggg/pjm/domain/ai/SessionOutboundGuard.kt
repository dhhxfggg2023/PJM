package com.dhhxfggg.pjm.domain.ai

/**
 * 按会话记住「本轮以前从用户文件里读到过的正文片段」。
 *
 * ### 为什么不能只存在单次 ask 里
 * 模型完全可以在第一问里读文件、在第二问里把正文拼进搜索词。
 * 片段如果只活在一次 ask 内，第二次搜索时列表已经空了 ——
 * 文件内容照样能到第三方，而单轮测试看不出来。
 *
 * ### 为什么分「钉住集合」+「滚动预算」两层
 * 旧实现只按 200k 字符预算从队首淘汰：模型只要连续读几篇大文件，
 * 就能把最早读到的合同正文挤出保护集合，再把它拼进检索词发出去。
 * 现在前 [MAX_PINNED_PER_SESSION] 条不同的归一化片段永久钉在本会话内，
 * 不参与字符预算淘汰；超出的部分才进入 [MAX_CHARS_PER_SESSION] 滚动窗口。
 * 两层都有硬上限，内存不会无限增长；会话删除/清空时精确清理。
 */
internal class SessionOutboundGuard {
    private class Bucket {
        val pinned = LinkedHashSet<String>()
        val rolling = LinkedHashSet<String>()
        var rollingChars = 0
    }

    private val bySession =
        object : LinkedHashMap<String, Bucket>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bucket>?): Boolean = size > MAX_SESSIONS
        }

    /** 当前会话已知的片段快照（钉住集合 + 滚动窗口）；调用方不持有内部集合 */
    @Synchronized
    fun fragments(sessionId: String): List<String> {
        val bucket = bySession[sessionId] ?: return emptyList()
        return (bucket.pinned + bucket.rolling).distinct()
    }

    /** 记下一条新片段；重复内容不会产生第二份 */
    @Synchronized
    fun remember(
        sessionId: String,
        fragment: String,
    ) {
        if (fragment.isBlank()) return
        val bucket = bySession.getOrPut(sessionId) { Bucket() }
        if (fragment in bucket.pinned || fragment in bucket.rolling) return
        if (bucket.pinned.size < MAX_PINNED_PER_SESSION) {
            bucket.pinned.add(fragment)
            return
        }
        bucket.rolling.add(fragment)
        bucket.rollingChars += fragment.length
        while (bucket.rolling.size > 1 && bucket.rollingChars > MAX_CHARS_PER_SESSION) {
            val eldest = bucket.rolling.iterator().next()
            bucket.rolling.remove(eldest)
            bucket.rollingChars -= eldest.length
        }
    }

    /** 会话被删除时调用 */
    @Synchronized
    fun forget(sessionId: String) {
        bySession.remove(sessionId)
    }

    /** 清空全部聊天记录时调用 */
    @Synchronized
    fun clear() {
        bySession.clear()
    }

    private companion object {
        const val MAX_SESSIONS = 64

        /** 每个会话永久保留的早期受保护片段条数上限（不受字符预算淘汰影响） */
        const val MAX_PINNED_PER_SESSION = 512

        /** 超出钉住集合后，滚动窗口保留的归一正文字符预算 */
        const val MAX_CHARS_PER_SESSION = 200_000
    }
}
