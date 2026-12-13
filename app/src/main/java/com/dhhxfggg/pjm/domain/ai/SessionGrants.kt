package com.dhhxfggg.pjm.domain.ai

/**
 * 「本次会话内不再询问」的授权表。
 *
 * ### 为什么必须按会话分键
 * 产品文案承诺的是「**本会话内**同类操作不再询问」。如果只用一份全局的工具名集合，
 * 用户在 A 会话点的「本次允许」会在 B 会话继续生效 —— 授权边界比界面承诺的宽，
 * 而且进程活着的整段时间都不会失效。
 *
 * ### 为什么单独成类
 * 它是授权边界的**唯一所有者**：ChatService 只调 [isGranted] / [grant]，
 * 会话删除时调 [forget]。把这份记账拆回 ChatService 里就没法在 JVM 单测里
 * 直接钉住「A 会话授权不影响 B 会话」这条不变量。
 *
 * 实现是同步的：调用发生在工具执行线程与 UI 线程，临界区只有一次哈希查找，
 * 没必要为此引入协程状态机。
 */
internal class SessionGrants {
    private val bySession = mutableMapOf<String, MutableSet<String>>()

    /** 记下「这个会话里允许了 [toolName]」；重复记不会产生第二份 */
    @Synchronized
    fun grant(
        sessionId: String,
        toolName: String,
    ) {
        bySession.getOrPut(sessionId) { mutableSetOf() }.add(toolName)
    }

    /** 该会话是否已授权过这个工具 */
    @Synchronized
    fun isGranted(
        sessionId: String,
        toolName: String,
    ): Boolean = bySession[sessionId]?.contains(toolName) == true

    /** 会话被删除时调用：授权跟着会话一起消失 */
    @Synchronized
    fun forget(sessionId: String) {
        bySession.remove(sessionId)
    }

    /** 清空全部聊天记录时调用 */
    @Synchronized
    fun clear() {
        bySession.clear()
    }
}
