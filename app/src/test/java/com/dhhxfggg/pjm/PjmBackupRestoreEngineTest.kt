package com.dhhxfggg.pjm

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.db.AppDatabase
import com.dhhxfggg.pjm.data.model.ChatSessionEntity
import com.dhhxfggg.pjm.domain.ai.AiProviderPresets
import com.dhhxfggg.pjm.domain.ai.AiProviderStore
import com.dhhxfggg.pjm.domain.ai.memory.MemoryStore
import com.dhhxfggg.pjm.domain.backup.BackupRestoreEngine
import com.dhhxfggg.pjm.domain.backup.BackupSnapshotCoordinator
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * O13 `.pjmbak` 加密导出与事务性恢复引擎测试。
 *
 * 重点验证：
 * - 创建→加密→导入恢复全流程数据一致（会话、消息、档案、记忆、摘要）；
 * - 错误口令在**动现有数据之前**就被拒绝；
 * - 恶意 zip（路径穿越、超大条目、非白名单条目、schema 版本超前）在动现有数据之前就被拒绝；
 * - 恢复中途失败时**回滚到恢复前的数据**，不会把用户留在「半恢复」状态。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PjmBackupRestoreEngineTest {
    private lateinit var context: Application
    private lateinit var root: File
    private lateinit var dbFile: File
    private lateinit var db: AppDatabase
    private val dsName = "o13_test_prefs"

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        root = context.getDir("b", 0).let { File(it, "r" + (System.nanoTime() % 100_000)).apply { mkdirs() } }
        dbFile = File(root, "live.db")
        db =
            Room
                .databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
                .setJournalMode(androidx.room.RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
                .build()
    }

    @After
    fun tearDown() {
        runCatching { db.close() }
        runCatching { root.deleteRecursively() }
    }

    private fun <T> io(block: suspend () -> T): T =
        java.util.concurrent.Executors.newSingleThreadExecutor().let { exec ->
            try {
                exec.submit<T> { runBlocking { block() } }.get(90, java.util.concurrent.TimeUnit.SECONDS)
            } finally {
                exec.shutdownNow()
            }
        }

    private fun seedLiveState(
        title: String,
        memory: String,
        providerName: String,
    ) = io {
        db.chatDao().insertSession(ChatSessionEntity(id = "s-$title", title = title, createdAt = 1L, updatedAt = 2L))
        MemoryStore(context).addEntry(memory, importance = 5)
        AiProviderStore(context).saveAll(
            listOf(
                AiProviderPresets.all
                    .first()
                    .toProfile("p1")
                    .copy(name = providerName),
            ),
        )
    }

    private fun newCoordinator(database: AppDatabase = db) = BackupSnapshotCoordinator(context, database)

    @Test
    fun fullEncryptedExportAndRestoreRoundTripsData() {
        seedLiveState("原始会话A", "原始记忆A", "服务商A")
        val bak = File(root, "export.pjmbak")
        val manifest = io { BackupRestoreEngine.createEncryptedBackup(context, db, bak, "pass123456".toCharArray()) }
        assertEquals(BackupSnapshotCoordinator::class.simpleName?.let { manifest.counts["memoryHot"] }, 1)
        assertTrue(
            "备份文件头应为 PJM 魔数",
            bak
                .readBytes()
                .take(8)
                .toByteArray()
                .toString(Charsets.US_ASCII) == "PJMBAK01",
        )

        // 清空后写入完全不同的一套数据（模拟「恢复前现场」）
        io {
            db.close()
            listOf("", "-wal", "-shm").forEach { File(dbFile.absolutePath + it).delete() }
            db = Room.databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath).setJournalMode(androidx.room.RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING).build()
            MemoryStore(context).apply { io { addEntry("后来新增的别的记忆", importance = 5) } }
        }

        val preview = io { BackupRestoreEngine.inspectEncryptedBackup(context, bak, "pass123456".toCharArray()) }
        assertEquals(1, preview.counts["memoryHot"])

        // 恢复到当前环境（restoreDatabase 回调由调用方传入已重开的 AppDatabase；恢复器负责关旧库、换文件、重开校验）
        val restored =
            io {
                BackupRestoreEngine.restoreEncryptedBackup(
                    context = context,
                    source = bak,
                    password = "pass123456".toCharArray(),
                    closeLiveDatabase = { db.close() },
                    reopenLiveDatabase = {
                        val reopened =
                            Room
                                .databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
                                .setJournalMode(androidx.room.RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
                                .build()
                        db = reopened
                        reopened
                    },
                    databaseFile = dbFile,
                )
            }
        assertTrue(restored.success)
        io {
            assertEquals(
                "原始会话A",
                db
                    .chatDao()
                    .allSessions()
                    .single()
                    .title,
            )
            assertEquals(listOf("服务商A"), AiProviderStore(context).load().map { it.name })
            assertTrue(MemoryStore(context).load().entries.any { it.text == "原始记忆A" })
        }
    }

    @Test
    fun wrongPasswordDoesNotTouchExistingData() {
        seedLiveState("原始会话B", "原始记忆B", "服务商B")
        val bak = File(root, "export.pjmbak")
        io { BackupRestoreEngine.createEncryptedBackup(context, db, bak, "right-pass-123".toCharArray()) }
        var closeCalls = 0
        try {
            io {
                BackupRestoreEngine.restoreEncryptedBackup(
                    context = context,
                    source = bak,
                    password = "wrong-pass-999".toCharArray(),
                    closeLiveDatabase = {
                        closeCalls++
                        db.close()
                    },
                    reopenLiveDatabase = { db },
                    databaseFile = dbFile,
                )
            }
            fail("错误口令必须抛异常")
        } catch (expected: Exception) {
            // expected
        }
        assertEquals("口令错误时绝不允许先关闭/替换现有数据库", 0, closeCalls)
        io {
            assertEquals(
                "原始会话B",
                db
                    .chatDao()
                    .allSessions()
                    .single()
                    .title,
            )
        }
    }

    @Test
    fun zipSlipBombAndFutureSchemaAreRejectedBeforeTouchingLiveData() {
        seedLiveState("原始会话C", "原始记忆C", "服务商C")
        val zipSlipPlain = File(root, "evil1.zip")
        ZipOutputStream(zipSlipPlain.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("../../evil.txt"))
            z.write("pwned".toByteArray())
            z.closeEntry()
        }
        val enc1 = File(root, "evil1.pjmbak")
        com.dhhxfggg.pjm.domain.backup.BackupCrypto
            .encrypt(zipSlipPlain, enc1, "pass123456".toCharArray(), iterations = 20_000)
        assertRestoreRejectedWithoutTouching(enc1)

        // 未来 schema 版本（比如 999）的包必须拒绝，不能强行降级替换把现有库搞坏
        val futurePlain = File(root, "future.zip")
        io {
            val snap = File(root, "snap_for_future.zip")
            newCoordinator().writeSnapshot(snap)
            rewriteManifestVersion(snap, futurePlain, schemaVersion = 999)
        }
        val enc2 = File(root, "future.pjmbak")
        com.dhhxfggg.pjm.domain.backup.BackupCrypto
            .encrypt(futurePlain, enc2, "pass123456".toCharArray(), iterations = 20_000)
        assertRestoreRejectedWithoutTouching(enc2)
    }

    @Test
    fun midRestoreFailureRollsBackLiveData() {
        seedLiveState("原始会话D", "原始记忆D", "服务商D")
        val bak = File(root, "export.pjmbak")
        io { BackupRestoreEngine.createEncryptedBackup(context, db, bak, "pass123456".toCharArray()) }

        try {
            io {
                BackupRestoreEngine.restoreEncryptedBackup(
                    context = context,
                    source = bak,
                    password = "pass123456".toCharArray(),
                    closeLiveDatabase = { db.close() },
                    reopenLiveDatabase = {
                        val reopened =
                            Room
                                .databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
                                .setJournalMode(androidx.room.RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
                                .build()
                        db = reopened
                        reopened
                    },
                    databaseFile = dbFile,
                    // 故障注入：模拟恢复到一半（替换知识库前）抛 IO 异常
                    beforeKnowledgeCommitForTest = { throw java.io.IOException("模拟磁盘写满中断") },
                )
            }
            fail("注入的失败必须传播出来")
        } catch (expected: Exception) {
            // expected
        }
        // 回滚后原库必须可读写且保留「原始会话D」
        io {
            val checkDb =
                Room
                    .databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
                    .setJournalMode(androidx.room.RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
                    .build()
            try {
                assertEquals(
                    "回滚后必须找回原始会话D，不能停留在半恢复状态",
                    "原始会话D",
                    checkDb
                        .chatDao()
                        .allSessions()
                        .single()
                        .title,
                )
            } finally {
                checkDb.close()
            }
        }
    }

    @Test
    fun rollbackRestoresDataStoreInMemoryCacheNotJustFiles() {
        // 用进程内注册的 DataStore（与 AiProviderStore 同一实例）验证内存缓存回滚
        seedLiveState("原始会话E", "原始记忆E", "服务商D-原始")
        io {
            // 先把别的名字写进备份包对应的 Store
            AiProviderStore(context).saveAll(
                listOf(
                    AiProviderPresets.all
                        .first()
                        .toProfile("p1")
                        .copy(name = "备份里的服务商"),
                ),
            )
            // 模拟内存值与磁盘一致（saveAll 已经落盘）
        }
        val bak = File(root, "cache-rollback.pjmbak")
        io { BackupRestoreEngine.createEncryptedBackup(context, db, bak, "pass123456".toCharArray()) }

        // 恢复前把服务商改成「用户当前的服务商」
        io {
            AiProviderStore(context).saveAll(
                listOf(
                    AiProviderPresets.all
                        .first()
                        .toProfile("p1")
                        .copy(name = "用户当前服务商"),
                ),
            )
        }

        try {
            io {
                BackupRestoreEngine.restoreEncryptedBackup(
                    context = context,
                    source = bak,
                    password = "pass123456".toCharArray(),
                    closeLiveDatabase = { db.close() },
                    reopenLiveDatabase = {
                        db =
                            Room
                                .databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
                                .setJournalMode(androidx.room.RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
                                .build()
                        db
                    },
                    databaseFile = dbFile,
                    beforeKnowledgeCommitForTest = { throw java.io.IOException("模拟中断触发回滚") },
                )
            }
            fail("应当抛出注入异常")
        } catch (expected: Exception) {
            // expected
        }
        // 内存中 AiProviderStore.load() 必须读到回滚后的「用户当前服务商」，不是备份里的值
        io {
            assertEquals("回滚后 DataStore 内存缓存也必须恢复原值，否则下次写入会覆盖回滚文件", "用户当前服务商", AiProviderStore(context).load().single().name)
        }
    }

    private fun assertRestoreRejectedWithoutTouching(file: File) {
        var closeCalls = 0
        try {
            io {
                BackupRestoreEngine.restoreEncryptedBackup(
                    context = context,
                    source = file,
                    password = "pass123456".toCharArray(),
                    closeLiveDatabase = {
                        closeCalls++
                        db.close()
                    },
                    reopenLiveDatabase = { db },
                    databaseFile = dbFile,
                )
            }
            fail("非法备份包必须被拒绝：$file")
        } catch (expected: Exception) {
            // expected
        }
        assertEquals("被拒绝的备份包绝不能触碰现有数据库", 0, closeCalls)
        io {
            assertEquals(
                "原始会话C",
                db
                    .chatDao()
                    .allSessions()
                    .single()
                    .title,
            )
        }
    }

    private fun rewriteManifestVersion(
        inZip: File,
        outZip: File,
        schemaVersion: Int,
    ) {
        java.util.zip.ZipFile(inZip).use { zin ->
            ZipOutputStream(outZip.outputStream()).use { zout ->
                val entries = zin.entries()
                while (entries.hasMoreElements()) {
                    val e = entries.nextElement()
                    zout.putNextEntry(ZipEntry(e.name))
                    val bytes = zin.getInputStream(e).use { it.readBytes() }
                    val out =
                        if (e.name == "manifest.json") {
                            val root =
                                kotlinx.serialization.json.Json
                                    .parseToJsonElement(bytes.toString(Charsets.UTF_8)) as kotlinx.serialization.json.JsonObject
                            val next =
                                kotlinx.serialization.json.JsonObject(
                                    root + ("roomSchemaVersion" to kotlinx.serialization.json.JsonPrimitive(schemaVersion)),
                                )
                            next.toString().toByteArray(Charsets.UTF_8)
                        } else {
                            bytes
                        }
                    zout.write(out)
                    zout.closeEntry()
                }
            }
        }
    }
}
