package com.dhhxfggg.pjm.domain.ai

/**
 * 按会话记住「本轮以前从用户文件里读到过的正文片段」。
 *
 * ### 为什么不能只存在单次 ask 里
 * 模型完全可以在第一问里读文件、在第二问里把正文拼进搜索词。
 * 片段如果只活在一次 ask 内，第二次搜索时列表已经空了 ——
 * 文件内容照样能到第三方，而单轮测试看不出来。
 *
 * ### 为什么按字符预算而不是条数设上限
 * 这是常驻进程的会话级状态，不设上限时内存只增不减。但片段条数上限过小
 * 会带来安全问题：模型只要先读几个大文件，就能把先前文件的受保护片段挤出
 * 表外，再外发早先读过的正文。因此每个会话按字符预算保留完整正文，
 * 只有预算真正耗尽时才淘汰最旧内容；会话被删除/清空时由 ChatService
 * 调 [forget]/[clear] 精确清理。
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
        list.add(fragment)
        while (list.size > 1 && list.sumOf { it.length } > MAX_CHARS_PER_SESSION) {
            list.removeAt(0)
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

        /** 每个会话保留的归一正文字符预算：足以覆盖多份长文档，又不会无限增长。 */
        const val MAX_CHARS_PER_SESSION = 200_000
    }
}
