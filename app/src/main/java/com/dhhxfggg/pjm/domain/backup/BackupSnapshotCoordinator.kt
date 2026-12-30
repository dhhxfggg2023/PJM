package com.dhhxfggg.pjm.domain.backup

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferencesFileSerializer
import com.dhhxfggg.pjm.data.db.AppDatabase
import com.dhhxfggg.pjm.domain.ai.AiPersonaStore
import com.dhhxfggg.pjm.domain.ai.AiProviderStore
import com.dhhxfggg.pjm.domain.ai.digest.SessionDigestStore
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeStore
import com.dhhxfggg.pjm.domain.ai.memory.MemoryArchive
import com.dhhxfggg.pjm.domain.ai.memory.MemoryCandidateStore
import com.dhhxfggg.pjm.domain.ai.memory.MemoryStore
import com.dhhxfggg.pjm.domain.util.DurableFiles
import com.dhhxfggg.pjm.domain.util.PjmLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 全量备份的统一快照协调器（O12）。
 *
 * ### 它收集什么
 * 1. **Room 一致性快照**（会话、消息、附件、文件索引、接管任务、历史记录）——
 *    关键难点是 WAL：新写入可能还躺在 `pjm_app_database-wal` 里，直接复制主 `.db` 会漏数据。
 * 2. **记忆热库 DataStore + 冷库 `memory_archive.jsonl` + 候选记忆 DataStore**；
 * 3. **会话摘要 DataStore**；
 * 4. **人格、服务档案、知识库（正文 + 元数据）与应用设置等白名单 DataStore**。
 *
 * ### 什么绝不进包
 * - 所有 AndroidKeyStore 密文与明文 API Key（`ai_search` 里的 `api_key` 键会被显式剔除）；
 * - 任何不在白名单里的 DataStore 文件。
 *
 * ### Room 快照为什么不 close 在线数据库
 * Room 2.8 的 `RoomDatabase.close()` 会永久关闭 `CloseBarrier`（close 后所有 DAO 抛异常），
 * 绝不能为导出备份把在线库关掉。这里在进程内快照锁下把 `.db` 与 `-wal` **成对复制**到临时目录，
 * 用独立 `SQLiteDatabase` 连接打开这份副本：SQLite 回放 WAL 并在关闭最后连接时自动 checkpoint，
 * 得到一份自包含、与某一瞬间一致的主库文件，再对它跑 `PRAGMA integrity_check` 验证。
 */
@Singleton
class BackupSnapshotCoordinator
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val database: AppDatabase,
    ) {
        private val appContext get() = context.applicationContext

        /**
         * 把当前全部本地数据收进一个未加密的快照 zip。
         *
         * @param target 输出 zip 文件（先写 `.tmp` 再原子替换）
         * @return 本次快照的 manifest（含计数与每个条目的 SHA-256）
         */
        suspend fun writeSnapshot(
            target: File,
            now: Long = System.currentTimeMillis(),
            includeCredentials: Boolean = false,
        ): BackupSnapshotFormat.Manifest =
            withContext(Dispatchers.IO) {
                snapshotMutex.withLock {
                    target.parentFile?.mkdirs()
                    val temp = File(target.absolutePath + ".tmp")
                    val hashes = sortedMapOf<String, String>()
                    try {
                        val staging = File(appContext.getDir("s", 0), "d" + (System.nanoTime() % 1_000_000)).apply { mkdirs() }
                        try {
                            val counts = mutableMapOf<String, Int>()
                            val manifest =
                                ZipOutputStream(FileOutputStream(temp).buffered()).use { zip ->
                                    // 1. Room 一致性快照
                                    val dbSnap = File(staging, "pjm_room_snapshot.db")
                                    writeRoomConsistentSnapshot(dbSnap)
                                    writeFileEntry(zip, BackupSnapshotFormat.ROOM_DB_ENTRY, dbSnap, hashes)
                                    dbSnap.delete()

                                    // 2. 记忆冷库
                                    val archive = MemoryArchive.read(appContext)
                                    val archiveLines =
                                        archive.joinToString("\n") { entry ->
                                            // 复用与冷库完全一致的行编码格式：{"e":{...}}
                                            "{\"e\":" +
                                                com.dhhxfggg.pjm.domain.ai.memory.MemoryCodec
                                                    .encodeEntry(entry)
                                                    .toString() + "}"
                                        } + if (archive.isEmpty()) "" else "\n"
                                    writeBytesEntry(zip, BackupSnapshotFormat.ARCHIVE_ENTRY, archiveLines.toByteArray(Charsets.UTF_8), hashes)

                                    // 3. 记忆与配置计数（来自各 Store 的当前读取结果）
                                    val book = MemoryStore(appContext).load()
                                    val candidates = MemoryCandidateStore(appContext).load()
                                    val digestsCount = SessionDigestStore(appContext).all.first().size
                                    val personas = AiPersonaStore(appContext).load()
                                    val providers = AiProviderStore(appContext).load()
                                    counts["memoryHot"] = book.entries.size
                                    counts["memoryArchive"] = archive.size
                                    counts["memoryCandidates"] = candidates.pending.size
                                    counts["digests"] = digestsCount
                                    counts["personas"] = personas.personas.size
                                    counts["providers"] = providers.size

                                    // 4. 白名单 DataStore（经 DataStore 自身读流再序列化：只含当前有效键，凭据键强制剔除）
                                    for (storeName in BackupSnapshotFormat.ALLOWED_DATASTORES) {
                                        val prefs = readDataStorePreferences(storeName)
                                        val clean = stripForbiddenKeys(prefs)
                                        if (clean.asMap().isEmpty() && prefs.asMap().isNotEmpty()) {
                                            PjmLogger.w(TAG, "DataStore $storeName 仅有敏感键，跳过写入快照")
                                            continue
                                        }
                                        val outBytes = java.io.ByteArrayOutputStream()
                                        PreferencesFileSerializer.writeTo(clean, outBytes)
                                        writeBytesEntry(
                                            zip,
                                            BackupSnapshotFormat.PREFERENCES_PREFIX + storeName + BackupSnapshotFormat.PREFERENCES_SUFFIX,
                                            outBytes.toByteArray(),
                                            hashes,
                                        )
                                    }

                                    // 5. 知识库原文（按元数据里的 id 精确收，不把孤儿文件带进备份）
                                    val docs = KnowledgeStore(appContext).load()
                                    var knowledgeCount = 0
                                    val knowledgeDir = File(appContext.filesDir, "knowledge")
                                    for (doc in docs) {
                                        val f = File(knowledgeDir, doc.id + ".txt")
                                        if (!f.isFile) continue
                                        val entryName = BackupSnapshotFormat.KNOWLEDGE_PREFIX + doc.id + ".txt"
                                        if (!BackupSnapshotFormat.isAllowedEntryName(entryName)) continue
                                        writeFileEntry(zip, entryName, f, hashes)
                                        knowledgeCount++
                                    }
                                    counts["knowledge"] = knowledgeCount

                                    // 6. 可选凭据（默认关闭；仅用户显式要求时导出，且只存在于整体口令加密的内层 zip）
                                    if (includeCredentials) {
                                        val creds = collectCredentials(providers.map { it.id })
                                        counts["credentials"] = creds.size
                                        if (creds.isNotEmpty()) {
                                            val json =
                                                kotlinx.serialization.json
                                                    .buildJsonObject {
                                                        put("v", JsonPrimitive(1))
                                                        put(
                                                            "profiles",
                                                            kotlinx.serialization.json.buildJsonObject {
                                                                creds.forEach { (k, v) -> put(k, JsonPrimitive(v)) }
                                                            },
                                                        )
                                                    }.toString()
                                                    .toByteArray(Charsets.UTF_8)
                                            writeBytesEntry(zip, BackupSnapshotFormat.CREDENTIALS_ENTRY, json, hashes)
                                        }
                                    }

                                    val builtManifest =
                                        BackupSnapshotFormat.Manifest(
                                            format = BackupSnapshotFormat.FORMAT,
                                            version = BackupSnapshotFormat.VERSION,
                                            createdAt = now,
                                            roomSchemaVersion = AppDatabase.VERSION,
                                            appVersionName = appVersionName(),
                                            counts = counts.toSortedMap(),
                                            entrySha256 = hashes.toMap(),
                                        )
                                    writeBytesEntry(
                                        zip,
                                        BackupSnapshotFormat.MANIFEST_ENTRY,
                                        BackupSnapshotFormat.encodeManifest(builtManifest).toByteArray(Charsets.UTF_8),
                                        null,
                                    )
                                    zip.finish()
                                    // 把 manifest 的哈希表回填到返回对象（zip 内的 manifest 不含自身哈希）
                                    builtManifest
                                }
                            // 必须等 use 关闭 ZipOutputStream 之后再替换目标文件：在 use 内 rename 时句柄尚未关闭，
                            // JDK 17 等 Windows 环境会因文件被占用导致 renameTo 返回 false。
                            DurableFiles.replaceFile(temp, target)
                            return@withLock manifest
                        } finally {
                            staging.deleteRecursively()
                        }
                    } catch (t: Throwable) {
                        temp.delete()
                        throw t
                    }
                }
            }

        /**
         * 在持有快照锁时复制 `.db`（与 `-wal` 若存在）到临时目录，用独立 SQLite 连接读出一致内容。
         */
        private fun writeRoomConsistentSnapshot(outDb: File) {
            // 确保在线库已初始化（Room 懒打开）
            val openHelper = database.openHelper
            openHelper.writableDatabase // touch 确保主文件与 WAL 已建
            // 生产 Room 用裸名 "pjm_app_database" 建库：openHelper.databaseName 会原样返回该裸名（相对 cwd /），
            // 直接 File(livePath).isFile 必为 false。用 Context.getDatabasePath 解析既支持裸名也支持绝对路径。
            val livePath = appContext.getDatabasePath(openHelper.databaseName).absolutePath
            val liveDb = File(livePath)
            val liveWal = File(livePath + "-wal")
            if (!liveDb.isFile) throw java.io.IOException("在线数据库文件不存在：$livePath")

            // 复制到临时目录时成对复制 db + wal；不带 -shm（SQLite 重开会自行重建 shm 索引）
            val workDir = File(outDb.parentFile, "p").apply { mkdirs() }
            val workDb = File(workDir, "snapshot.db")
            try {
                // 先跑一次 TRUNCATE checkpoint，并在复制期间持有 SQLite 写事务阻止并发 WAL 写/checkpoint。
                val locker = SQLiteDatabase.openDatabase(livePath, null, SQLiteDatabase.OPEN_READWRITE)
                try {
                    locker.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
                    locker.beginTransaction()
                    try {
                        liveDb.copyTo(workDb, overwrite = true)
                        // WAL 已在写事务下冻结；若 checkpoint 后仍有新事务页，复制 WAL 一并带回一致点
                        if (liveWal.isFile && liveWal.length() > 0L) {
                            liveWal.copyTo(File(workDir, "snapshot.db-wal"), overwrite = true)
                        }
                    } finally {
                        locker.endTransaction()
                    }
                } finally {
                    locker.close()
                }
                val copy =
                    SQLiteDatabase.openDatabase(
                        workDb.absolutePath,
                        null,
                        SQLiteDatabase.OPEN_READWRITE,
                    )
                try {
                    // 把 WAL 里已提交的数据合并回快照库主文件，并截断 WAL
                    copy.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
                    // 完整性检查：快照库必须能通过
                    copy.rawQuery("PRAGMA integrity_check", null).use { cursor ->
                        val result = if (cursor.moveToFirst()) cursor.getString(0) else ""
                        if (!result.equals("ok", ignoreCase = true)) {
                            throw java.io.IOException("Room 快照完整性检查未通过：$result")
                        }
                    }
                } finally {
                    copy.close()
                }
                outDb.parentFile?.mkdirs()
                workDb.copyTo(outDb, overwrite = true)
            } finally {
                workDir.deleteRecursively()
            }
        }

        private suspend fun readDataStorePreferences(name: String): Preferences {
            val file = File(appContext.filesDir, "datastore/$name.preferences_pb")
            if (!file.isFile) {
                return androidx.datastore.preferences.core
                    .emptyPreferences()
            }
            return runCatching {
                file.inputStream().use { PreferencesFileSerializer.readFrom(it) }
            }.getOrElse { e ->
                PjmLogger.w(TAG, "读取 DataStore $name 失败，跳过该文件", e)
                androidx.datastore.preferences.core
                    .emptyPreferences()
            }
        }

        private fun stripForbiddenKeys(prefs: Preferences): Preferences =
            prefs.toMutablePreferences().apply {
                for (key in asMap().keys.toList()) {
                    if (BackupSnapshotFormat.isForbiddenPreferenceKey(key.name)) remove(key)
                }
            }

        private fun writeFileEntry(
            zip: ZipOutputStream,
            name: String,
            file: File,
            hashes: MutableMap<String, String>?,
        ) {
            val digest = MessageDigest.getInstance("SHA-256")
            zip.putNextEntry(ZipEntry(name))
            file.inputStream().buffered().use { input ->
                val buf = ByteArray(64 * 1024)
                var n: Int
                while (input.read(buf).also { n = it } >= 0) {
                    zip.write(buf, 0, n)
                    digest.update(buf, 0, n)
                }
            }
            zip.closeEntry()
            if (hashes != null) hashes[name] = digest.digest().joinToString("") { "%02x".format(it) }
        }

        private fun writeBytesEntry(
            zip: ZipOutputStream,
            name: String,
            bytes: ByteArray,
            hashes: MutableMap<String, String>?,
        ) {
            zip.putNextEntry(ZipEntry(name))
            zip.write(bytes)
            zip.closeEntry()
            if (hashes != null) hashes[name] = sha256Hex(bytes)
        }

        /**
         * 读取各档案 API Key 的明文（**只用于用户显式开启凭据导出**）。
         * 在默认导出路径中绝不会被调用；返回后马上序列化进内层加密 zip 条目，不落地明文文件。
         */
        private fun collectCredentials(profileIds: List<String>): Map<String, String> {
            val out = sortedMapOf<String, String>()
            for (id in profileIds) {
                val key =
                    runCatching {
                        com.dhhxfggg.pjm.domain.ai.AiCredentialStore
                            .loadForProfile(appContext, id)
                    }.getOrDefault("")
                if (key.isNotBlank()) out[id] = key
            }
            return out
        }

        private fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        private fun appVersionName(): String =
            runCatching {
                @Suppress("DEPRECATION")
                appContext.packageManager
                    .getPackageInfo(appContext.packageName, 0)
                    .versionName
                    .orEmpty()
            }.getOrDefault("")

        companion object {
            private const val TAG = "BackupSnapshot"

            /** 进程内串行化快照与恢复：避免两个备份同时复制 WAL 或恢复与导出交错 */
            internal val snapshotMutex = Mutex()
        }
    }
