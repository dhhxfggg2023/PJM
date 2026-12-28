package com.dhhxfggg.pjm.domain.util

import android.content.Context

/**
 * 存放在 `pjm_misc_prefs` 中的一次性迁移标志的唯一所有者。
 *
 * 文件名与键名字面值不可改：否则老用户升级后会读不到标志而重跑历史迁移。
 */
internal object MigrationFlags {
    internal const val PREFS_FILE_NAME = "pjm_misc_prefs"
    internal const val KEY_TEXTS_CATEGORY_MIGRATED = "texts_category_migrated"

    fun isTextsCategoryMigrated(context: Context): Boolean = prefs(context).getBoolean(KEY_TEXTS_CATEGORY_MIGRATED, false)

    /** 用 commit() 同步落盘：标志未落盘就杀进程会导致迁移重跑。 */
    fun markTextsCategoryMigrated(context: Context) {
        prefs(context).edit().putBoolean(KEY_TEXTS_CATEGORY_MIGRATED, true).commit()
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS_FILE_NAME, Context.MODE_PRIVATE)
}
