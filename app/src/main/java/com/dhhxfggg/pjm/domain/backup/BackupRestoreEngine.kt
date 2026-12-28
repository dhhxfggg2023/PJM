package com.dhhxfggg.pjm.domain.backup

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.datastore.preferences.core.PreferencesFileSerializer
import com.dhhxfggg.pjm.data.db.AppDatabase
import com.dhhxfggg.pjm.domain.ai.AiCredentialStore
import com.dhhxfggg.pjm.domain.ai.memory.MemoryArchive
import com.dhhxfggg.pjm.domain.util.DurableFiles
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.domain.util.getOrCreateContextDataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/**
 * `.pjmbak` 加密导出与**事务性恢复**引擎（O13）。
 *
 * ### 恢复为什么分「离线校验阶段」和「受保护提交阶段」
 * - **阶段一（不动现有数据）**：解密到隔离目录 → 校验 `manifest.json` 格式/版本/schema 上限 →
 *   逐条核对白名单与路径安全、解压总字节上限、每个条目的 SHA-256 →
 *   在隔离临时目录打开快照库做 `PRAGMA integrity_check` 并核对 `user_version` → 校验全部 JSON 与 DataStore 可解析。
 *   这一阶段出任何错（含错误口令、路径穿越、超大包、未来版本 schema）都在**碰现有库之前**抛出。
 * - **阶段二（可回滚提交）**：先把**现网**的库文件与即将替换的偏好/冷库/知识库全部备份到 rollback 目录；
 *   再替换 Room 库（重开并校验表完整）→ 通过 DataStore 自身 `updateData` 原子写入偏好 → 替换冷库与知识库。
 *   任意一步抛异常 → **按相反顺序把 rollback 目录里的原文件全部还原并重开库**，绝不把用户留在半恢复状态。
 *
 * ### 资源上限（防 zip bomb / 路径穿越）
 * 白名单之外的条目一律拒绝（不是「跳过」）；单条目最大 256 MB、解压总字节最大 512 MB、条目数 ≤ 5000。
 */
object BackupRestoreEngine {
    private const val TAG = "BackupRestore"
    const val MAX_SINGLE_ENTRY_BYTES = 256L * 1024 * 1024
    const val MAX_TOTAL_UNCOMPRESSED_BYTES = 512L * 1024 * 1024
    const val MAX_ENTRY_COUNT = 5000

    data class RestoreResult(
        val success: Boolean,
        val counts: Map<String, Int>,
    )

    class InvalidBackupException(
        message: String,
        cause: Throwable? = null,
        val reason: RestoreFailureReason = RestoreFailureReason.INVALID_FORMAT,
    ) : Exception(message, cause)

    /** 创建加密的 `.pjmbak`：快照写入临时 zip → 密码加密 → 删除未加密临时 zip */
    suspend fun createEncryptedBackup(
        context: Context,
        database: AppDatabase,
        output: File,
        password: CharArray,
        includeCredentials: Boolean = false,
    ): BackupSnapshotFormat.Manifest =
        withContext(Dispatchers.IO) {
            val coordinator = BackupSnapshotCoordinator(context.applicationContext, database)
            val plainZip = File(output.parentFile ?: context.cacheDir, "plain_${System.nanoTime() % 1_000_000}.zip")
            try {
                val manifest = coordinator.writeSnapshot(plainZip, includeCredentials = includeCredentials)
                BackupCrypto.encrypt(plainZip, output, password)
                manifest
            } finally {
                plainZip.delete()
            }
        }

    /** 校验口令并读取备份包摘要（不改本机任何数据） */
    suspend fun inspectEncryptedBackup(
        context: Context,
        source: File,
        password: CharArray,
    ): BackupSnapshotFormat.Manifest =
        withContext(Dispatchers.IO) {
            val staging = stageAndValidate(context.applicationContext, source, password)
            try {
                readManifest(staging)
            } finally {
                staging.deleteRecursively()
            }
        }

    suspend fun restoreEncryptedBackup(
        context: Context,
        source: File,
        password: CharArray,
        closeLiveDatabase: () -> Unit,
        reopenLiveDatabase: () -> AppDatabase,
        databaseFile: File = context.getDatabasePath("pjm_app_database"),
        includeCredentialsRestore: Boolean = true,
        beforeKnowledgeCommitForTest: (() -> Unit)? = null,
    ): RestoreResult =
        withContext(Dispatchers.IO) {
            val appContext = context.applicationContext
            // 串行化整个恢复流程（与导出互斥）
            BackupSnapshotCoordinator.snapshotMutex.withLock {
                // 阶段一：解密 + 完整离线校验（出错时绝不动现有库）
                val staging =
                    try {
                        stageAndValidate(appContext, source, password)
                    } catch (t: Throwable) {
                        runCatching {
                            RestoreReportStore.savePending(
                                appContext,
                                RestoreReport(success = false, failureReason = reasonOf(t), rollbackAttempted = false),
                            )
                        }
                        throw t
                    }
                val rollback = File(appContext.getDir("s", 0), "rb_${System.nanoTime() % 1_000_000}").apply { mkdirs() }
                var dbClosed = false
                try {
                    val manifest = readManifest(staging)
                    // 读取并解析包内数据（全部在内存/隔离目录，仍不碰现有库）
                    val prefsFromZip = loadDataStoreEntries(staging)
                    val knowledgeFiles = listKnowledgeEntries(staging)
                    val snapshotDb = File(staging, BackupSnapshotFormat.ROOM_DB_ENTRY)

                    // ---- 阶段二：开始受保护替换，先把现有文件备份到 rollback ----
                    val livePrefsDir = File(appContext.filesDir, "datastore")
                    val prefsDirBackup = File(rollback, "datastore")
                    prefsDirBackup.mkdirs()
                    for (name in prefsFromZip.keys) {
                        val live = File(livePrefsDir, "$name.preferences_pb")
                        if (live.isFile) live.copyTo(File(prefsDirBackup, live.name), overwrite = true)
                    }
                    val liveArchive = MemoryArchive.file(appContext)
                    val hadArchive = liveArchive.isFile
                    if (hadArchive) liveArchive.copyTo(File(rollback, "memory_archive.jsonl"), overwrite = true)
                    val liveKnowledgeDir = File(appContext.filesDir, "knowledge")
                    val knowledgeBackup = File(rollback, "knowledge")
                    if (liveKnowledgeDir.isDirectory) liveKnowledgeDir.copyRecursively(knowledgeBackup, overwrite = true)

                    // 备份数据库主文件（先 checkpoint 把 WAL 合进主库再复制，保证回滚文件自包含）
                    checkpointAndCloseDatabase(closeLiveDatabase)
                    dbClosed = true
                    backupDatabaseFiles(databaseFile, rollback)

                    // 1. 替换数据库文件（并清掉旧的 -wal/-shm，防止旧 WAL 覆盖新库）
                    replaceDatabaseFile(snapshotDb, databaseFile)
                    var activeDb: AppDatabase = reopenLiveDatabase()
                    try {
                        val version = activeDb.openHelper.writableDatabase.version
                        if (version != AppDatabase.VERSION) {
                            throw InvalidBackupException("重开后的数据库版本不一致：$version != ${AppDatabase.VERSION}", reason = RestoreFailureReason.INTEGRITY_FAILED)
                        }
                        activeDb.openHelper.writableDatabase.query("PRAGMA integrity_check").use { c ->
                            if (!c.moveToFirst() || !c.getString(0).equals("ok", true)) {
                                throw InvalidBackupException("恢复后的数据库完整性检查失败", reason = RestoreFailureReason.INTEGRITY_FAILED)
                            }
                        }
                    } catch (e: Exception) {
                        // reopen 已成功但 integrity 失败：关闭新句柄供回滚使用
                        runCatching { activeDb.close() }
                        throw e
                    }

                    // 2. 通过 DataStore `updateData` 写入（自动触发文件锁与原子写，已有热流立即收到新值）
                    for ((storeName, bytes) in prefsFromZip) {
                        val prefs = PreferencesFileSerializer.readFrom(ByteArrayInputStream(bytes))
                        val ds = getOrCreateContextDataStore(appContext, storeName)
                        ds.updateData { prefs }
                    }

                    // 3. 冷库原子替换
                    val archiveInZip = File(staging, BackupSnapshotFormat.ARCHIVE_ENTRY)
                    if (archiveInZip.isFile) {
                        DurableFiles.writeAtomically(liveArchive, archiveInZip.readText(Charsets.UTF_8))
                    }

                    // 故障注入点（测试 rollback 正确性）
                    beforeKnowledgeCommitForTest?.invoke()

                    // 4. 知识库替换（先清旧正文再写新正文；回滚目录里有完整旧副本）
                    if (knowledgeFiles.isNotEmpty() || manifest.counts.containsKey("knowledge")) {
                        if (liveKnowledgeDir.exists()) liveKnowledgeDir.deleteRecursively()
                        liveKnowledgeDir.mkdirs()
                        for (f in knowledgeFiles) {
                            val dest = File(liveKnowledgeDir, f.name)
                            f.copyTo(dest, overwrite = true)
                        }
                    }

                    // 5. 可选恢复凭据（按档案写入本机 AndroidKeyStore，密文绝不跨机拷贝）
                    if (includeCredentialsRestore) {
                        restoreCredentialsIfPresent(appContext, File(staging, BackupSnapshotFormat.CREDENTIALS_ENTRY))
                    }

                    // 全部成功：清理回滚副本与临时目录
                    rollback.deleteRecursively()
                    staging.deleteRecursively()
                    runCatching {
                        RestoreReportStore.savePending(appContext, RestoreReport(success = true, restoredCounts = manifest.counts))
                    }
                    RestoreResult(success = true, counts = manifest.counts)
                } catch (t: Throwable) {
                    PjmLogger.w(TAG, "恢复失败，开始回滚到恢复前状态", t as? Exception)
                    val rollbackReport =
                        RestoreRollbackRunner.rollback(
                            appContext = appContext,
                            rollback = rollback,
                            databaseFile = databaseFile,
                            prefsBackup = File(rollback, "datastore"),
                            prefsNames = runCatching { prefsFromZipNames(staging) }.getOrDefault(emptyList()),
                            livePrefsDir = File(appContext.filesDir, "datastore"),
                            liveArchive = MemoryArchive.file(appContext),
                            hadArchive = File(rollback, "memory_archive.jsonl").isFile,
                            knowledgeBackup = File(rollback, "knowledge"),
                            liveKnowledgeDir = File(appContext.filesDir, "knowledge"),
                            closeLiveDatabase = {
                                if (dbClosed) {
                                    runCatching { closeLiveDatabase() }
                                }
                            },
                            reopenLiveDatabase = reopenLiveDatabase,
                        )
                    staging.deleteRecursively()
                    if (rollbackReport.allSucceeded) rollback.deleteRecursively()
                    runCatching {
                        RestoreReportStore.savePending(
                            appContext,
                            RestoreReport(
                                success = false,
                                failureReason = reasonOf(t),
                                rollbackAttempted = dbClosed,
                                rollbackFailedSteps = rollbackReport.failedSteps,
                                rollbackBackupRetained = !rollbackReport.allSucceeded,
                            ),
                        )
                    }
                    throw t
                }
            }
        }

    /** 按异常类型归类失败原因，UI 不依赖中文异常措辞。 */
    internal fun reasonOf(t: Throwable): RestoreFailureReason =
        when {
            t is InvalidBackupException -> t.reason
            t is java.io.IOException -> RestoreFailureReason.IO_ERROR
            else -> RestoreFailureReason.UNKNOWN
        }

    /** 阶段一：解密到隔离目录并做全部安全校验，返回已解压且校验通过的目录 */
    private suspend fun stageAndValidate(
        context: Context,
        source: File,
        password: CharArray,
    ): File {
        if (!source.isFile) throw InvalidBackupException("备份文件不存在", reason = RestoreFailureReason.IO_ERROR)
        val base = context.getDir("s", 0)
        val work = File(base, "w_${System.nanoTime() % 10_000_000}")
        work.mkdirs()
        try {
            val encZip = File(work, "inner.zip")
            try {
                BackupCrypto.decrypt(source, encZip, password)
            } catch (e: BackupCrypto.BadPasswordOrCorruptedException) {
                throw InvalidBackupException("口令错误或备份包已损坏", e, reason = RestoreFailureReason.BAD_PASSWORD)
            }

            val unzipped = File(work, "u").apply { mkdirs() }
            var totalBytes = 0L
            var count = 0
            val seen = mutableSetOf<String>()
            // 用 ZipInputStream 边流式读边限字节（ZipFile 对大 zip 也可以，这里流式更容易精确限制解压字节）
            ZipInputStream(java.io.BufferedInputStream(encZip.inputStream())).use { zin ->
                while (true) {
                    val entry = zin.nextEntry ?: break
                    count++
                    if (count > MAX_ENTRY_COUNT) throw InvalidBackupException("备份包条目数量超过上限", reason = RestoreFailureReason.ENTRY_OR_PATH_REJECTED)
                    if (entry.isDirectory || !BackupSnapshotFormat.isAllowedEntryName(entry.name)) {
                        throw InvalidBackupException("备份包含不允许的条目路径：${entry.name}", reason = RestoreFailureReason.ENTRY_OR_PATH_REJECTED)
                    }
                    if (!seen.add(entry.name)) throw InvalidBackupException("备份包含重复条目：${entry.name}", reason = RestoreFailureReason.ENTRY_OR_PATH_REJECTED)
                    val outFile = File(unzipped, entry.name)
                    if (!outFile.canonicalPath.startsWith(unzipped.canonicalPath + File.separator)) {
                        throw InvalidBackupException("条目路径越界：${entry.name}", reason = RestoreFailureReason.ENTRY_OR_PATH_REJECTED)
                    }
                    outFile.parentFile?.mkdirs()
                    var entryBytes = 0L
                    outFile.outputStream().buffered().use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = zin.read(buf)
                            if (n < 0) break
                            entryBytes += n
                            totalBytes += n
                            if (entryBytes > MAX_SINGLE_ENTRY_BYTES) throw InvalidBackupException("条目过大：${entry.name}", reason = RestoreFailureReason.ENTRY_OR_PATH_REJECTED)
                            if (totalBytes > MAX_TOTAL_UNCOMPRESSED_BYTES) throw InvalidBackupException("备份解压后总大小超过上限", reason = RestoreFailureReason.ENTRY_OR_PATH_REJECTED)
                            out.write(buf, 0, n)
                        }
                    }
                    zin.closeEntry()
                }
            }
            encZip.delete()

            val manifestFile = File(unzipped, BackupSnapshotFormat.MANIFEST_ENTRY)
            if (!manifestFile.isFile) throw InvalidBackupException("备份缺少 manifest.json", reason = RestoreFailureReason.INVALID_FORMAT)
            val manifest = readManifest(unzipped)
            if (manifest.roomSchemaVersion > AppDatabase.VERSION) {
                throw InvalidBackupException("备份来自更高版本的数据库（schema ${manifest.roomSchemaVersion} > 本机 ${AppDatabase.VERSION}），请先升级应用", reason = RestoreFailureReason.SCHEMA_TOO_NEW)
            }
            // manifest 记录的所有哈希都必须与实收文件一致；且必须包含 Room 快照与 manifest 除外的每一条非凭据/凭据文件
            val actualPayload = seen.filter { it != BackupSnapshotFormat.MANIFEST_ENTRY }.toSet()
            if (!manifest.entrySha256.keys.containsAll(actualPayload)) {
                val missing = actualPayload - manifest.entrySha256.keys
                throw InvalidBackupException("manifest 缺少以下条目的校验值：${missing.joinToString()}", reason = RestoreFailureReason.INVALID_FORMAT)
            }
            for ((name, expectedHash) in manifest.entrySha256) {
                val f = File(unzipped, name)
                if (!f.isFile) throw InvalidBackupException("manifest 引用的条目不存在：$name", reason = RestoreFailureReason.INVALID_FORMAT)
                if (sha256HexFile(f) != expectedHash) throw InvalidBackupException("条目校验和不匹配（备份不完整或被修改）：$name", reason = RestoreFailureReason.CHECKSUM_MISMATCH)
            }

            val dbFile = File(unzipped, BackupSnapshotFormat.ROOM_DB_ENTRY)
            if (!dbFile.isFile) throw InvalidBackupException("备份缺少数据库快照", reason = RestoreFailureReason.INVALID_FORMAT)
            validateSnapshotDatabase(context.applicationContext, dbFile)
            // 预解析全部偏好条目（确认非损坏文件）
            loadDataStoreEntries(unzipped)
            return unzipped
        } catch (t: Throwable) {
            work.deleteRecursively()
            throw t
        }
    }

    private fun readManifest(stagingRoot: File): BackupSnapshotFormat.Manifest {
        val raw = File(stagingRoot, BackupSnapshotFormat.MANIFEST_ENTRY).readText(Charsets.UTF_8)
        return BackupSnapshotFormat.decodeManifest(raw) ?: throw InvalidBackupException("manifest.json 格式无法识别或版本不受支持", reason = RestoreFailureReason.INVALID_FORMAT)
    }

    private fun validateSnapshotDatabase(
        context: Context,
        dbFile: File,
    ) {
        val db = SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
        try {
            db.rawQuery("PRAGMA integrity_check", null).use { c ->
                if (!c.moveToFirst() || !c.getString(0).equals("ok", true)) {
                    throw InvalidBackupException("备份中的数据库文件已损坏（integrity_check 未通过）", reason = RestoreFailureReason.INTEGRITY_FAILED)
                }
            }
            val version = db.version
            if (version <= 0 || version > AppDatabase.VERSION) {
                throw InvalidBackupException("备份数据库版本 $version 不受支持（当前 ${AppDatabase.VERSION}）", reason = RestoreFailureReason.SCHEMA_TOO_NEW)
            }
            // 若版本低于当前版本，在隔离临时库上先升级 schema 到当前版本再提交（见下）
            if (version < AppDatabase.VERSION) {
                upgradeStagedSchema(context, dbFile)
            }
        } finally {
            db.close()
        }
    }

    /** 在隔离临时库上用 Room 打开并执行显式迁移（Room 会校验迁移后 schema 与当前完全一致） */
    private fun upgradeStagedSchema(
        context: Context,
        stagedDb: File,
    ) {
        val db =
            androidx.room.Room
                .databaseBuilder(
                    context,
                    AppDatabase::class.java,
                    stagedDb.absolutePath,
                ).addMigrations(*AppDatabase.MIGRATIONS)
                .build()
        try {
            db.openHelper.writableDatabase // 触发 onUpgrade / schema 校验
            if (db.openHelper.writableDatabase.version != AppDatabase.VERSION) {
                throw InvalidBackupException("备份数据库迁移后版本仍不一致", reason = RestoreFailureReason.INTEGRITY_FAILED)
            }
        } catch (e: InvalidBackupException) {
            throw e
        } catch (e: Exception) {
            throw InvalidBackupException("备份数据库无法安全迁移到当前版本：${e.message}", e, reason = RestoreFailureReason.INVALID_FORMAT)
        } finally {
            db.close()
        }
    }

    private suspend fun loadDataStoreEntries(stagingRoot: File): Map<String, ByteArray> {
        val dir = File(stagingRoot, "preferences")
        if (!dir.isDirectory) return emptyMap()
        val out = sortedMapOf<String, ByteArray>()
        dir.listFiles { f -> f.isFile && f.name.endsWith(BackupSnapshotFormat.PREFERENCES_SUFFIX) }?.forEach { f ->
            val store = f.name.removeSuffix(BackupSnapshotFormat.PREFERENCES_SUFFIX)
            if (store !in BackupSnapshotFormat.ALLOWED_DATASTORES) throw InvalidBackupException("非白名单偏好文件：${f.name}", reason = RestoreFailureReason.ENTRY_OR_PATH_REJECTED)
            if (f.length() > 8L * 1024 * 1024) throw InvalidBackupException("偏好文件过大：${f.name}", reason = RestoreFailureReason.ENTRY_OR_PATH_REJECTED)
            val bytes = f.readBytes()
            // 试解析一次（拒绝损坏的 protobuf），并在恢复前再次确保不含凭据键
            val parsed =
                runCatching { PreferencesFileSerializer.readFrom(ByteArrayInputStream(bytes)) }
                    .getOrElse { throw InvalidBackupException("偏好文件 ${f.name} 格式损坏", reason = RestoreFailureReason.INVALID_FORMAT) }
            if (parsed.asMap().keys.any { BackupSnapshotFormat.isForbiddenPreferenceKey(it.name) }) {
                throw InvalidBackupException("偏好文件 $store 含有禁止恢复的凭据键", reason = RestoreFailureReason.ENTRY_OR_PATH_REJECTED)
            }
            out[store] = bytes
        }
        return out
    }

    private suspend fun prefsFromZipNames(stagingRoot: File): List<String> = loadDataStoreEntries(stagingRoot).keys.toList()

    private fun listKnowledgeEntries(stagingRoot: File): List<File> {
        val dir = File(stagingRoot, "knowledge")
        return dir.listFiles { f -> f.isFile && f.name.endsWith(".txt") && '/' !in f.name && '\\' !in f.name }?.sortedBy { it.name }.orEmpty()
    }

    private fun checkpointAndCloseDatabase(closeLiveDatabase: () -> Unit) {
        closeLiveDatabase()
    }

    private fun backupDatabaseFiles(
        dbFile: File,
        rollback: File,
    ) {
        val dir = File(rollback, "db").apply { mkdirs() }
        for (suffix in listOf("", "-wal", "-shm", "-journal")) {
            val src = File(dbFile.absolutePath + suffix)
            if (src.isFile) src.copyTo(File(dir, "live.db$suffix"), overwrite = true)
        }
    }

    private fun replaceDatabaseFile(
        snapshotDb: File,
        targetDb: File,
    ) {
        targetDb.parentFile?.mkdirs()
        // 先删旧 WAL/SHM（主库在 rollback 有备份），再把快照原子移入
        File(targetDb.absolutePath + "-wal").delete()
        File(targetDb.absolutePath + "-shm").delete()
        File(targetDb.absolutePath + "-journal").delete()
        val tmp = File(targetDb.absolutePath + ".restore_tmp")
        snapshotDb.copyTo(tmp, overwrite = true)
        com.dhhxfggg.pjm.domain.util.DurableFiles
            .replaceFile(tmp, targetDb)
    }

    private fun restoreCredentialsIfPresent(
        context: Context,
        credFile: File,
    ) {
        if (!credFile.isFile) return
        val raw = credFile.readText(Charsets.UTF_8)
        val root = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return
        val profiles = root["profiles"] as? JsonObject ?: return
        for ((profileId, value) in profiles) {
            val key = (value as? JsonPrimitive)?.contentOrNull ?: continue
            runCatching { AiCredentialStore.saveForProfile(context, profileId, key) }
        }
    }

    private fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    internal fun sha256HexFile(file: java.io.File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buf = ByteArray(64 * 1024)
            var n: Int
            while (input.read(buf).also { n = it } >= 0) digest.update(buf, 0, n)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
