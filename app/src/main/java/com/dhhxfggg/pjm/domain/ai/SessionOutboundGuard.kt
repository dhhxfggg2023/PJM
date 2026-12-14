package com.dhhxfggg.pjm.domain.ai

/**
 * 按会话记住「本轮以前从用户文件里读到过的正文片段」。
 *
 * ### 为什么不能只存在单次 ask 里
 * 模型完全可以在第一问里读文件、在第二问里把正文拼进搜索词。
 * 片段如果只活在一次 ask 内，第二次搜索时列表已经空了 ——
 * 文件内容照样能到第三方，而单轮测试看不出来。
 *
 * ### 为什么必须设上限
 * 这是常驻进程的会话级状态：不设上限时，用户聊得越久、读的文件越多，
 * 内存只增不减。上限按「最近读到的片段」保留；会话被删除/清空时由
 * ChatService 调 [forget]/[clear] 精确清理。
 *
 * 淘汰最老会话不会造成越权，只是那一轮之后不再做跨轮比对；
 * 真正要保证的是「同一个会话的近期内容不会被下一次搜索带走」。
 */
internal class SessionOutboundGuard {
    private val bySession =
        object : LinkedHashMap<String, MutableList<String>>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MutableList<String>>?): Boolean = size > MAX_SESSIONS
        }

    /** 当前会话已知的片段快照；调用方不持有内部列表 */
    @Synchronized
    fun fragments(sessionId: String): List<String> = bySession[sessionId]?.toList().orEmpty()

    /** 记下一条新片段；重复内容不会产生第二份 */
    @Synchronized
    fun remember(
        sessionId: String,
        fragment: String,
    ) {
        if (fragment.isBlank()) return
        val list = bySession.getOrPut(sessionId) { mutableListOf() }
        if (fragment in list) return
        if (list.size >= MAX_FRAGMENTS) list.removeAt(0)
        list.add(fragment)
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
        const val MAX_FRAGMENTS = 16
    }
}
