package com.dhhxfggg.pjm.domain.util

/**
 * 应用安装包备份失败后的清理判定，纯 Kotlin、不依赖 Context 与 Room。
 *
 * 两条规则必须分开：普通失败要 shred 半截文件；取消信号若在数据库提交之后才到达，
 * 该文件已是合法入库产物，再删就会留下「有行、无文件」的幽灵条目。
 * 抽成纯函数后，回归测试不需要任何 Android 模拟。
 *
 * 普通分支只负责删除可能已 rename 出来的目标，临时文件由复制过程自行清理。
 */
enum class BackupCleanupDecision {
    /** 不删任何文件：已提交入库，或从未写出过文件 */
    NOTHING,

    /** 删除本次复制残留的目标文件（半截 APK 或未入库的完整 APK） */
    SHRED_TARGET,
}

/**
 * 普通失败（IO、空间不足、建实体失败）后的清理决策。
 *
 * [targetExists] 由调用方检查，纯函数不访问文件系统。
 */
fun decideFailureCleanup(targetExists: Boolean): BackupCleanupDecision = if (targetExists) BackupCleanupDecision.SHRED_TARGET else BackupCleanupDecision.NOTHING

/**
 * 取消时的清理决策。
 *
 * @param committed 数据库写入是否已提交；提交之后到达的取消信号不得删除文件
 * @param targetExists 目标文件是否存在；不存在时无需删除
 */
fun decideCancellationCleanup(
    committed: Boolean,
    targetExists: Boolean,
): BackupCleanupDecision = if (!committed && targetExists) BackupCleanupDecision.SHRED_TARGET else BackupCleanupDecision.NOTHING
