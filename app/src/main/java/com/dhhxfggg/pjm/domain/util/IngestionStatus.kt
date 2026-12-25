package com.dhhxfggg.pjm.domain.util

import android.content.Context
import com.dhhxfggg.pjm.R

/**
 * 入库收尾横幅文案的唯一所有者。
 *
 * 有失败时绝不能再说「任务全部完成」：进度横幅是用户最先看到的反馈，
 * 文案必须与结果提示一致，否则会出现「显示成功、实际什么都没导入」。
 */
internal object IngestionStatus {
    /** 整批都在等用户输入密码时不应弹「导入完成：成功 0」绿色横幅 */
    fun shouldNotifyStoreSuccess(summary: IngestionSummary): Boolean = !(summary.passwordRequiredCount > 0 && summary.imported == 0 && summary.failed == 0 && summary.skipped == 0)

    fun finalMessage(
        context: Context,
        imported: Int,
        failed: Int,
    ): String =
        if (failed > 0) {
            context.getString(R.string.status_import_failed, imported, failed)
        } else {
            context.getString(R.string.status_all_tasks_complete)
        }

    /** 收尾：同步状态文字、把进度推到 100%，并更新顶部进度横幅（有失败时标红）。 */
    fun reportFinal(
        context: Context,
        imported: Int,
        failed: Int,
        onStatus: (String) -> Unit,
        onProgress: (Float) -> Unit,
        passwordRequired: Int = 0,
    ) {
        // 等待用户输入密码：不宣称「任务全部完成」，也不标红为失败，只明确提示有几包在等密码
        if (passwordRequired > 0 && failed == 0) {
            val msg = context.getString(R.string.status_archive_password_required_count, passwordRequired)
            onStatus(msg)
            CabinetManager.updateProgress(1f, msg, taskId = CabinetTasks.TASK_STORE, isError = false)
            return
        }
        val message = finalMessage(context, imported, failed)
        onStatus(message)
        onProgress(1f)
        CabinetManager.updateProgress(1f, message, taskId = CabinetTasks.TASK_STORE, isError = failed > 0)
    }
}
