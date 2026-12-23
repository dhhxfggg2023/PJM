package com.dhhxfggg.pjm

import android.app.Application
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.db.AppDatabase
import com.dhhxfggg.pjm.data.model.ChatSessionEntity
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.ai.AiPersona
import com.dhhxfggg.pjm.domain.ai.AiPersonaBook
import com.dhhxfggg.pjm.domain.ai.AiPersonaStore
import com.dhhxfggg.pjm.domain.ai.AiProviderPresets
import com.dhhxfggg.pjm.domain.ai.AiProviderStore
import com.dhhxfggg.pjm.domain.ai.digest.SessionDigest
import com.dhhxfggg.pjm.domain.ai.digest.SessionDigestStore
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeStore
import com.dhhxfggg.pjm.domain.ai.memory.MemoryCandidateDraft
import com.dhhxfggg.pjm.domain.ai.memory.MemoryCandidateStore
import com.dhhxfggg.pjm.domain.ai.memory.MemoryStore
import com.dhhxfggg.pjm.domain.backup.BackupCrypto
import com.dhhxfggg.pjm.domain.backup.BackupSnapshotCoordinator
import com.dhhxfggg.pjm.domain.backup.BackupSnapshotFormat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipFile

/**
 * O12 统一备份快照协调器：把 Room 一致快照、热/冷记忆、候选记忆、摘要、人格、服务档案、
 * 设置与知识库收进同一个快照包；API Key / 加密凭据一律不进入快照。
 *
 * 同时验证 `.pjmbak` 密码封包原语（[BackupCrypto]）的错误口令/篡改拒绝能力，供 O13 直接复用。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class FullBackupSnapshotTest {
    private lateinit var context: Application
    private lateinit var dbFile: File
    private lateinit var db: AppDatabase
    private lateinit var rootDir: File
    private val testRoot: File get() = rootDir

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        rootDir = context.getDir("s", 0).let { base -> File(base, "t" + (System.nanoTime() % 100_000)).apply { mkdirs() } }
        dbFile = File(rootDir, "t.db")
        dbFile.parentFile?.mkdirs()
        listOf("", "-wal", "-shm").forEach { File(dbFile.absolutePath + it).delete() }
        db =
            Room
                .databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
                .setJournalMode(androidx.room.RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
                .build()
    }

    @After
    fun tearDown() {
        runCatching { db.close() }
        listOf("", "-wal", "-shm").forEach { File(dbFile.absolutePath + it).delete() }
        runCatching { rootDir.deleteRecursively() }
    }

    private fun <T> io(block: suspend () -> T): T =
        java.util.concurrent.Executors.newSingleThreadExecutor().let { exec ->
            try {
                exec.submit<T> { kotlinx.coroutines.runBlocking { block() } }.get(60, java.util.concurrent.TimeUnit.SECONDS)
            } finally {
                exec.shutdownNow()
            }
        }

    @Test
    fun snapshotContainsAllStoresAndRoomWalRowsInOneConsistentPackage() {
        val coordinator = BackupSnapshotCoordinator(context, db)
        val out = File(testRoot.apply { mkdirs() }, "snapshot.zip")

        io {
            db.fileDao().upsert(
                FileEntity(
                    id = 1,
                    relativePath = "vault/a.bin",
                    name = "a.bin",
                    size = 42,
                    category = "others",
                    lastModified = 100L,
                    isImage = false,
                    extension = "bin",
                    contentHash = "h1",
                    importedAt = 100L,
                ),
            )
            db.chatDao().insertSession(ChatSessionEntity(id = "s1", title = "测试会话", createdAt = 1L, updatedAt = 2L))
            db.chatDao().insertMessage(
                com.dhhxfggg.pjm.data.model.ChatMessageEntity(
                    id = 10L,
                    sessionId = "s1",
                    role = "user",
                    content = "问题甲",
                    createdAt = 11L,
                ),
            )
            val ms = MemoryStore(context)
            ms.saveSettings(
                com.dhhxfggg.pjm.domain.ai.memory
                    .AiMemorySettings(masterEnabled = true),
            )
            ms.addEntry("用户喜欢深色模式", importance = 4)
            MemoryArchive_appendOne(context)
            MemoryCandidateStore(context).enqueue("s1", listOf(MemoryCandidateDraft(text = "用户养了一只橘猫", kind = com.dhhxfggg.pjm.domain.ai.memory.MemoryCandidate.Kind.FACT)))
            SessionDigestStore(context).save("s1", SessionDigest("前情提要", 10L, 1, 12L))
            AiPersonaStore(context).save(
                AiPersonaBook(personas = listOf(AiPersona(id = "default", name = "默认", prompt = "简洁"), AiPersona(id = "p2", name = "犀利", prompt = "直接")), defaultId = "p2"),
            )
            AiProviderStore(context).saveAll(
                listOf(
                    AiProviderPresets.all
                        .first()
                        .toProfile("prof-1")
                        .copy(name = "我的服务"),
                    AiProviderPresets.all.last().toProfile("prof-2"),
                ),
            )
            AiProviderStore(context).setActiveId("prof-1")
            KnowledgeStore(context).addDocument("备忘", "备份要包含这份知识库正文", source = "text")
            // 直接在 ai_search DataStore 里写入密文形态字符串，验证快照会剔除 api_key
            writeRawSearchApiKey("v1:ciphertext-placeholder-DO-NOT-EXPORT")
            coordinator.writeSnapshot(out)
        }

        assertTrue("快照 zip 必须生成且非空", out.isFile && out.length() > 0)
        ZipFile(out).use { zip ->
            val entries =
                zip
                    .entries()
                    .asSequence()
                    .map { it.name }
                    .toList()
            assertTrue("必须带 manifest.json，实际：$entries", "manifest.json" in entries)
            assertTrue("必须带 Room 一致性快照 db，实际：$entries", BackupSnapshotFormat.ROOM_DB_ENTRY in entries)
            assertFalse("Room 快照不能残留 -wal/-shm（必须合并成单一自包含库）", entries.any { it.startsWith(BackupSnapshotFormat.ROOM_DB_ENTRY) && it != BackupSnapshotFormat.ROOM_DB_ENTRY })
            assertTrue("必须带热记忆 DataStore", "preferences/ai_memory.preferences_pb" in entries)
            assertTrue("必须带候选记忆 DataStore", "preferences/ai_memory_candidates.preferences_pb" in entries)
            assertTrue("必须带会话摘要 DataStore", "preferences/session_digests.preferences_pb" in entries)
            assertTrue("必须带人格 DataStore", "preferences/ai_persona.preferences_pb" in entries)
            assertTrue("必须带服务档案 DataStore", "preferences/ai_providers.preferences_pb" in entries)
            assertTrue("必须带知识库原文", entries.any { it.startsWith("knowledge/") && it.endsWith(".txt") })
            val searchEntry = zip.getEntry("preferences/ai_search.preferences_pb")
            assertTrue("非敏感的搜索 endpoint 必须保留在 ai_search 里", searchEntry != null)
            if (searchEntry != null) {
                val raw = zip.getInputStream(searchEntry).use { it.readBytes() }
                assertFalse("ai_search 里的 api_key 绝不能进快照", raw.toString(Charsets.ISO_8859_1).contains("DO-NOT-EXPORT"))
            }
            zip.getInputStream(zip.getEntry("manifest.json")).use { input ->
                val text = input.readBytes().toString(Charsets.UTF_8)
                assertTrue(text.contains(BackupSnapshotFormat.FORMAT))
                assertTrue(text.contains("\"memoryHot\":1"))
                assertTrue(text.contains("\"memoryArchive\":1"))
                assertTrue(text.contains("\"memoryCandidates\":1"))
                assertTrue(text.contains("\"providers\":2"))
                assertTrue(text.contains("\"personas\":2"))
            }

            // 独立打开快照里的 Room 库验证数据完整（尤其是还在 WAL 里没合并回主库的消息）
            val checkDir = File(testRoot, "verify-room").apply { mkdirs() }
            val extractedDb = File(checkDir, "snap.db")
            zip.getInputStream(zip.getEntry(BackupSnapshotFormat.ROOM_DB_ENTRY)).use { input ->
                extractedDb.outputStream().use { input.copyTo(it) }
            }
            val verifyDb = Room.databaseBuilder(context, AppDatabase::class.java, extractedDb.absolutePath).build()
            try {
                io {
                    assertEquals(
                        "测试会话",
                        verifyDb
                            .chatDao()
                            .allSessions()
                            .single()
                            .title,
                    )
                    assertEquals(
                        "问题甲",
                        verifyDb
                            .chatDao()
                            .messages("s1")
                            .single()
                            .content,
                    )
                    assertEquals(
                        "vault/a.bin",
                        verifyDb
                            .fileDao()
                            .getFilesByCategoryOnce("others")
                            .single()
                            .relativePath,
                    )
                }
            } finally {
                verifyDb.close()
            }
        }
    }

    private suspend fun writeRawSearchApiKey(value: String) {
        val prefs =
            androidx.datastore.preferences.core.mutablePreferencesOf(
                stringPreferencesKey("api_key") to value,
                stringPreferencesKey("endpoint") to "https://api.tavily.com/search",
            )
        val target = java.io.File(context.filesDir, "datastore/ai_search.preferences_pb")
        target.parentFile?.mkdirs()
        target.outputStream().use {
            androidx.datastore.preferences.core.PreferencesFileSerializer
                .writeTo(prefs, it)
        }
    }

    private suspend fun MemoryArchive_appendOne(ctx: android.content.Context) {
        com.dhhxfggg.pjm.domain.ai.memory.MemoryArchive.append(
            ctx,
            listOf(
                com.dhhxfggg.pjm.domain.ai.memory.MemoryEntry(
                    id = "cold-1",
                    text = "冷库里的旧偏好",
                    importance = 2,
                    createdAt = 50L,
                ),
            ),
        )
    }

    @Test
    fun entryWhitelistRejectsTraversalAndForbiddenFiles() {
        val forbidden =
            listOf(
                "../evil",
                "a/../../b",
                "/abs",
                "C:/win",
                "preferences/evil.preferences_pb",
                "database/pjm_app_database.db-wal",
                "database/other.db",
                "files/other.txt",
                "knowledge/../../x.txt",
                "knowledge/",
                "",
            )
        forbidden.forEach { assertFalse("必须拒绝：$it", BackupSnapshotFormat.isAllowedEntryName(it)) }
        assertTrue(BackupSnapshotFormat.isAllowedEntryName(BackupSnapshotFormat.ROOM_DB_ENTRY))
        assertTrue(BackupSnapshotFormat.isAllowedEntryName("preferences/ai_memory.preferences_pb"))
        assertFalse(BackupSnapshotFormat.isAllowedEntryName("preferences/unknown_store.preferences_pb"))
        assertTrue(BackupSnapshotFormat.isForbiddenPreferenceKey("api_key"))
        assertFalse(BackupSnapshotFormat.isForbiddenPreferenceKey("profiles"))
    }

    @Test
    fun pbkdf2FallbackMatchesStandardVectors() {
        // 标准 PBKDF2-HMAC-SHA256 已知向量（pass/salt, 1 / 2 / 4096 轮）
        val expected =
            mapOf(
                1 to "120fb6cffcf8b32c43e7225256c4f837a86548c92ccc35480805987cb70be17b",
                2 to "ae4d0c95af6b46d32d0adff928f06dd02a303f8ef3c251dfd6e2d85a95474c43",
                4096 to "c5e478d59288c841aa530db6845c4c8d962893a001ce4e11a4963873aa98134a",
            )
        for ((iter, hex) in expected) {
            val got = BackupCrypto.deriveKey("password".toCharArray(), "salt".toByteArray(), iter, forceJdkPbkdf2 = true)
            assertEquals("JDK 回退 PBKDF2 结果必须与标准向量一致（$iter 轮）", hex, got.joinToString("") { "%02x".format(it) })
        }
    }

    @Test
    fun backupCryptoRejectsWrongPasswordAndTampering() {
        val plain = File(testRoot.apply { mkdirs() }, "plain.txt").apply { writeText("秘密数据".repeat(5000)) }
        val enc = File(testRoot, "sealed.pjmbak")
        val dec = File(testRoot, "opened.txt")
        BackupCrypto.encrypt(plain, enc, "correct horse battery".toCharArray(), iterations = 20_000)
        assertTrue("密文文件头必须带 PJM 标识且不含明文片段", String(enc.readBytes().copyOf(8)) == BackupCrypto.MAGIC_TEXT)
        BackupCrypto.decrypt(enc, dec, "correct horse battery".toCharArray())
        assertEquals(plain.readText(), dec.readText())

        try {
            BackupCrypto.decrypt(enc, dec, "wrong password".toCharArray())
            fail("错误口令必须抛异常")
        } catch (expected: BackupCrypto.BadPasswordOrCorruptedException) {
            // expected
        }

        // 翻转密文尾部一字节（篡改）→ 必须拒绝
        val tampered = File(testRoot, "tampered.pjmbak")
        val bytes = enc.readBytes()
        bytes[bytes.size - 5] = (bytes[bytes.size - 5].toInt() xor 0x40).toByte()
        tampered.writeBytes(bytes)
        try {
            BackupCrypto.decrypt(tampered, dec, "correct horse battery".toCharArray())
            fail("被篡改的密文必须抛异常")
        } catch (expected: BackupCrypto.BadPasswordOrCorruptedException) {
            // expected
        }

        // 篡改头部 KDF 迭代次数（降级攻击）→ 因 header 作为 AAD 必须认证失败
        val headerTampered = File(testRoot, "header-tampered.pjmbak")
        val b2 = enc.readBytes()
        val text = String(b2, Charsets.ISO_8859_1)
        val modified = text.replaceFirst("20000", "20001")
        assertTrue(modified.length == text.length)
        headerTampered.writeBytes(modified.toByteArray(Charsets.ISO_8859_1))
        try {
            BackupCrypto.decrypt(headerTampered, dec, "correct horse battery".toCharArray())
            fail("篡改头部参数必须抛异常")
        } catch (expected: BackupCrypto.BadPasswordOrCorruptedException) {
            // expected
        }
    }
}
