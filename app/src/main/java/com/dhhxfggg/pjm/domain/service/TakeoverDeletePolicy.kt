package com.dhhxfggg.pjm.domain.service

/**
 * 「接管后删除原文件」的三级回退策略。
 *
 * 背景：原文件删除失败是接管流程里最常见的用户可见故障 —— 文件已经安全入库，
 * 但相册里还留着原件，用户会以为「接管没生效」或「重复占空间」。
 *
 * 真实成因（Android 11+ 且未授予 MANAGE_EXTERNAL_STORAGE 时）：
 * 1. `contentResolver.delete()` 直接抛 SecurityException（需要用户逐次确认）；
 * 2. 退一步写 `IS_TRASHED = 1` 同样需要那笔授权，一样失败；
 * 3. 于是每张图都落进 DELETE_FAILED，只能等用户点通知手动重试。
 *
 * 第三级回退是有特权通道（内置 shell 服务 / Shizuku）时**按真实路径直接删文件**：
 * shell 身份不受媒体库授权模型约束，删掉文件后媒体库会自行清理对应行。
 * 这条路径原本只用在 B 站下载清理，接管链路漏掉了。
 *
 * 本对象刻意不依赖 android.*：纯逻辑才能在 JVM 单测里覆盖「某级抛异常仍继续」这类行为，
 * 日志由调用方按返回值打印。
 */
internal object TakeoverDeletePolicy {
    /** 删除结果：前三种都算成功，只是走通的路径不同（用于日志区分） */
    enum class Outcome {
        DIRECT,
        TRASH,
        PRIVILEGED,
        FAILED,
        ;

        val succeeded: Boolean get() = this != FAILED
    }

    /**
     * 依次尝试：直接删除 → 移入回收站 → 特权路径删除。
     *
     * @param direct 返回受影响行数，> 0 视为成功
     * @param trash 返回受影响行数，> 0 视为成功
     * @param privileged 特权路径删除（按真实路径），true 视为成功
     */
    suspend fun attempt(
        direct: suspend () -> Int,
        trash: suspend () -> Int,
        privileged: suspend () -> Boolean,
    ): Outcome {
        if (runLevel(direct) > 0) return Outcome.DIRECT
        if (runLevel(trash) > 0) return Outcome.TRASH
        if (runLevel { if (privileged()) 1 else 0 } > 0) return Outcome.PRIVILEGED
        return Outcome.FAILED
    }

    /** 单级尝试：异常收敛成 0，保证后续级别仍会被执行 */
    private suspend fun runLevel(block: suspend () -> Int): Int =
        try {
            block()
        } catch (e: Exception) {
            // 单级失败不是终点：上面还有别的通道可走，这里绝不能把异常抛给调用方
            0
        }
}
