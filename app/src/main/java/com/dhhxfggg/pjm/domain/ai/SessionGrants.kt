package com.dhhxfggg.pjm.domain.ai

/**
 * 「本次会话内不再询问」的授权表。
 *
 * ### 为什么必须按会话分键
 * 产品文案承诺的是「**本会话内**同类操作不再询问」。如果只用一份全局的授权键集合，
 * 用户在 A 会话点的「本次允许」会在 B 会话继续生效 —— 授权边界比界面承诺的宽，
 * 而且进程活着的整段时间都不会失效。
 *
 * ### 为什么单独成类
 * 它是授权边界的**唯一所有者**：ChatService 只调 [isGranted] / [grant]。
 * 授权键由 [sessionGrantKey] 生成：声明按文件绑定的工具按实体 relativePath 分开，其余按工具名。
 * 会话删除时调 [forget]。把这份记账拆回 ChatService 里就没法在 JVM 单测里
 * 直接钉住「A 会话授权不影响 B 会话」这条不变量。
 *
 * 实现是同步的：调用发生在工具执行线程与 UI 线程，临界区只有一次哈希查找，
 * 没必要为此引入协程状态机。
 */
internal class SessionGrants {
    private val bySession = mutableMapOf<String, MutableSet<String>>()

    /** 已观察到的策略代数；由 ChatService 在每轮开始时同步。 */
    private var seenEpoch: Long = 0L

    /**
     * 观察到策略代数变化时清空全部旧授权。
     *
     * 停用后立刻重新启用不会恢复旧授权：代数在真正停用的写入里单调增加，
     * 不依赖下一轮恰好看到 disabled 名单。
     */
    @Synchronized
    fun syncPolicyEpoch(epoch: Long) {
        if (epoch != seenEpoch) {
            bySession.clear()
            seenEpoch = epoch
        }
    }

    /** 记下「这个会话里允许了 [toolName]」；参数可能是 `工具名|路径` */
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

    /**
     * 撤销某个工具在**所有会话**里的既有授权。
     *
     * ### 为什么停用一个能力必须同时撤掉它的授权
     * 授权键形如 `工具名` 或 `工具名|路径`。用户点了「本会话不再询问」之后，
     * 又在设置里把那个能力停用，再重新启用 —— 如果授权还留着，
     * 重新启用的那一刻就会**直接静默执行**，用户根本没再确认过。
     * 那是「关掉再打开」这个动作里最容易被忽略的一层：用户以为重新启用
     * 等于恢复默认（要问），实际恢复了上次的放行。
     *
     * 授权一旦撤销就不回来：重新启用后再次执行仍会问一次。
     * 宁可多问一次，也不要让一次「关掉再打开」变成永久放行。
     */
    @Synchronized
    fun revokeTool(toolName: String) {
        if (toolName.isBlank()) return
        bySession.values.forEach { keys ->
            // 键可能是 `工具名` 或 `工具名|路径`，按前缀精确到分隔符，避免误伤同名子串
            keys.removeAll { key -> key == toolName || key.startsWith(toolName + "|") }
        }
    }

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
