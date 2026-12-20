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
    ) {
        val message = finalMessage(context, imported, failed)
        onStatus(message)
        onProgress(1f)
        CabinetManager.updateProgress(1f, message, taskId = CabinetTasks.TASK_STORE, isError = failed > 0)
    }
}
