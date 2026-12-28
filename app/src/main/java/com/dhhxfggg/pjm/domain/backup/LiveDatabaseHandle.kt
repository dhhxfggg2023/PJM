package com.dhhxfggg.pjm.domain.backup

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import com.dhhxfggg.pjm.data.db.AppDatabase

/** 全量恢复期间现网数据库句柄的唯一所有者：关旧库、重开校验、并在重启前清理临时句柄。 */
internal class LiveDatabaseHandle(
    context: Context,
    private val liveDb: AppDatabase,
    private val dbName: String = "pjm_app_database",
) {
    private val appContext = context.applicationContext
    private var transientDb: AppDatabase? = null

    fun closeLiveDatabase() {
        runCatching { liveDb.close() }
    }

    fun reopenLiveDatabase(): AppDatabase {
        val reopened =
            Room
                .databaseBuilder(appContext, AppDatabase::class.java, dbName)
                .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
                .addMigrations(*AppDatabase.MIGRATIONS)
                .build()
        transientDb = reopened
        return reopened
    }

    fun closeTransientHandles() {
        transientDb?.let { runCatching { it.close() } }
        transientDb = null
    }
}
