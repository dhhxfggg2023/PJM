package com.dhhxfggg.pjm.domain.backup

import android.content.Context
import androidx.datastore.preferences.core.PreferencesFileSerializer
import com.dhhxfggg.pjm.data.db.AppDatabase
import com.dhhxfggg.pjm.domain.util.DurableFiles
import com.dhhxfggg.pjm.domain.util.getOrCreateContextDataStore
import java.io.File

/** 恢复提交阶段失败时的逐组件回滚结果：每步失败单独记录，不静默吞掉。 */
internal data class RollbackReport(
    val restoredSteps: List<String> = emptyList(),
    val failedSteps: List<String> = emptyList(),
) {
    val allSucceeded: Boolean get() = failedSteps.isEmpty()
}

/** 把现网数据按相反顺序还原：每类组件独立捕获，失败步骤如实返回给调用方决定保留回滚副本。 */
internal object RestoreRollbackRunner {
    internal const val STEP_DATABASE = "database"
    internal const val STEP_PREFERENCES = "preferences"
    internal const val STEP_MEMORY_ARCHIVE = "memory_archive"
    internal const val STEP_KNOWLEDGE = "knowledge"

    suspend fun rollback(
        appContext: Context,
        rollback: File,
        databaseFile: File,
        prefsBackup: File,
        prefsNames: List<String>,
        livePrefsDir: File,
        liveArchive: File,
        hadArchive: Boolean,
        knowledgeBackup: File,
        liveKnowledgeDir: File,
        closeLiveDatabase: () -> Unit,
        reopenLiveDatabase: () -> AppDatabase,
    ): RollbackReport {
        val restored = ArrayList<String>()
        val failed = ArrayList<String>()
        runCatching { closeLiveDatabase() }
        // 1. 还原 DB（dbDir 为空说明还没替换过 DB，不动它）
        val dbBackupDir = File(rollback, "db")
        if (dbBackupDir.isDirectory) {
            runCatching {
                for (suffix in listOf("", "-wal", "-shm", "-journal")) {
                    val bak = File(dbBackupDir, "live.db$suffix")
                    val dst = File(databaseFile.absolutePath + suffix)
                    if (bak.isFile) bak.copyTo(dst, overwrite = true) else dst.delete()
                }
                reopenLiveDatabase().close()
            }.fold(
                onSuccess = { restored += STEP_DATABASE },
                onFailure = { failed += STEP_DATABASE },
            )
        }
        // 2. 还原偏好：走 updateData 刷新磁盘与 DataStore 内存缓存
        runCatching {
            for (name in prefsNames) {
                val bakFile = File(prefsBackup, "$name.preferences_pb")
                val restoredPrefs =
                    if (bakFile.isFile) {
                        runCatching { bakFile.inputStream().use { PreferencesFileSerializer.readFrom(it) } }.getOrNull()
                    } else {
                        null
                    }
                getOrCreateContextDataStore(appContext, name).updateData {
                    restoredPrefs ?: androidx.datastore.preferences.core
                        .emptyPreferences()
                }
            }
        }.fold(
            onSuccess = { restored += STEP_PREFERENCES },
            onFailure = { failed += STEP_PREFERENCES },
        )
        // 3. 还原冷库
        runCatching {
            val old = File(rollback, "memory_archive.jsonl")
            if (hadArchive && old.isFile) DurableFiles.writeAtomically(liveArchive, old.readText(Charsets.UTF_8)) else liveArchive.delete()
        }.fold(
            onSuccess = { restored += STEP_MEMORY_ARCHIVE },
            onFailure = { failed += STEP_MEMORY_ARCHIVE },
        )
        // 4. 还原知识库
        runCatching {
            if (liveKnowledgeDir.exists()) liveKnowledgeDir.deleteRecursively()
            if (knowledgeBackup.isDirectory) knowledgeBackup.copyRecursively(liveKnowledgeDir, overwrite = true)
        }.fold(
            onSuccess = { restored += STEP_KNOWLEDGE },
            onFailure = { failed += STEP_KNOWLEDGE },
        )
        return RollbackReport(restored, failed)
    }
}
