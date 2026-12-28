package com.dhhxfggg.pjm.domain.backup

import android.content.Context
import androidx.core.content.edit

/** 全量恢复结论的持久化：进程重启前必须同步落盘，冷启动后只消费一次。 */
internal object RestoreReportStore {
    internal const val PREFS_FILE_NAME = "pjm_restore_report"
    private const val KEY_PENDING = "pending_report"

    fun savePending(
        context: Context,
        report: RestoreReport,
    ) {
        context.applicationContext.getSharedPreferences(PREFS_FILE_NAME, Context.MODE_PRIVATE).edit(commit = true) {
            putString(KEY_PENDING, RestoreReportCodec.encode(report))
        }
    }

    /** 只读不清除；消费完成后由调用方显式调用 [clearPending]。 */
    fun peekPending(context: Context): RestoreReport? =
        RestoreReportCodec.decode(
            context.applicationContext.getSharedPreferences(PREFS_FILE_NAME, Context.MODE_PRIVATE).getString(KEY_PENDING, null),
        )

    fun clearPending(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS_FILE_NAME, Context.MODE_PRIVATE).edit(commit = true) {
            remove(KEY_PENDING)
        }
    }
}
