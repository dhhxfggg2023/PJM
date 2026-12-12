package com.dhhxfggg.pjm

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.db.AppDatabase
import com.dhhxfggg.pjm.data.db.FileDao
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.ai.sentPayloadObject
import com.dhhxfggg.pjm.domain.ai.tool.DeleteDuplicatesTool
import com.dhhxfggg.pjm.domain.ai.tool.FindDuplicatesTool
import com.dhhxfggg.pjm.domain.util.CabinetCategories
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.CabinetScanner
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * AI 的查重 / 去重工具。
 *
 * ### 为什么这组断言必须有
 * `delete_duplicates` 删的是**用户真实文件**。它比界面上的「清理重复」更危险：
 * 界面里用户能一张张勾选，这里只有模型给的一个策略。
 * 所以安全不变量必须是**结构性的**（模型传不了要删的路径），并且被测试钉住：
 *  1. 只删查重结果里被标为「推荐删除」的文件 —— 不重复的一个都不许动；
 *  2. 每组至少留一份；
 *  3. dryRun 时一个字节都不删。
 *
 * 与界面用同一套引擎这点也在这里钉住：两组用例各自跑真实
 * [CabinetManager.findDuplicateFiles]，而不是造一份假分组。
 */
@RunWith(RobolectricTestRunner::class)
// 不拉起真实 MainApplication：它的 onCreate 会起后台协程，与用例写的库文件抢同一个 filesDir
@Config(sdk = [34], application = Application::class)
class AiDuplicateToolsTest {
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var fileDao: FileDao

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        fileDao = db.fileDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    /** 写一个文件进资源柜并登记（与 DuplicateStaleHashTest 同一套写法） */
    private fun putFile(
        name: String,
        content: ByteArray,
    ): FileEntity {
        val dir = CabinetManager.getCategoryDir(context, CabinetCategories.CAT_TEXTS).apply { mkdirs() }
        val file = File(dir, name).apply { writeBytes(content) }
        return FileEntity(
            relativePath = CabinetCategories.CAT_TEXTS + "/" + name,
            name = name,
            size = file.length(),
            category = CabinetCategories.CAT_TEXTS,
            lastModified = file.lastModified(),
            isImage = false,
            extension = name.substringAfterLast('.', ""),
            contentHash = CabinetScanner.calculateHash(file),
            importedAt = file.lastModified(),
            importedDay = 0,
        )
    }

    private fun payloadOf(envelope: ToolEnvelope): JsonObject {
        assertTrue("工具应当成功返回，实际是 $envelope", envelope is ToolEnvelope.Ok)
        val obj = sentPayloadObject((envelope as ToolEnvelope.Ok).payload)
        assertNotNull("回执 payload 必须能解成 JSON 对象", obj)
        return obj!!
    }

    @Test
    fun findDuplicatesReportsOneRemovableFileForAnIdenticalPair() =
        runBlocking {
            val bytes = "SAME-CONTENT".toByteArray()
            val a = putFile("dup-a.txt", bytes)
            val b = putFile("dup-b.txt", bytes)
            val unique = putFile("unique.txt", "NOT-A-DUP".toByteArray())
            fileDao.upsertAll(listOf(a, b, unique))

            val result = FindDuplicatesTool(context, fileDao).execute(emptyMap())
            val payload = payloadOf(result)

            assertEquals("应当有一组重复", 1, payload["groupCount"]?.let { (it as JsonPrimitive).content.toInt() })
            assertEquals(
                "可删除数是 1（两个相同文件留一个）",
                1,
                payload["duplicateFiles"]?.let { (it as JsonPrimitive).content.toInt() },
            )
            val groups = payload["groups"]!!.toString()
            assertTrue("必须把分组报出来", groups.contains("dup-"))
        }

    @Test
    fun deleteDuplicatesDryRunDeletesNothing() =
        runBlocking {
            val bytes = "DRY-RUN".toByteArray()
            val a = putFile("dry-a.txt", bytes)
            val b = putFile("dry-b.txt", bytes)
            fileDao.upsertAll(listOf(a, b))

            val result =
                DeleteDuplicatesTool(context, fileDao).execute(
                    mapOf("dryRun" to JsonPrimitive("true")),
                )
            val payload = payloadOf(result)
            assertEquals("演练不许真删", 0, (payload["deleted"] as JsonPrimitive).content.toInt())
            assertEquals("演练要报出会删几个", 1, (payload["wouldDelete"] as JsonPrimitive).content.toInt())

            val dir = CabinetManager.getCategoryDir(context, CabinetCategories.CAT_TEXTS)
            assertNotNull("两个文件都必须还在", fileDao.findByRelativePath(a.relativePath))
            assertNotNull(fileDao.findByRelativePath(b.relativePath))
            assertTrue(File(dir, "dry-a.txt").exists())
            assertTrue(File(dir, "dry-b.txt").exists())
        }

    @Test
    fun deleteDuplicatesKeepsOnePerGroupAndNeverTouchesUniqueFiles() =
        runBlocking {
            val bytes = "REAL-DELETE".toByteArray()
            val a = putFile("keep-a.txt", bytes)
            val b = putFile("keep-b.txt", bytes)
            val unique = putFile("keep-unique.txt", "UNIQUE-CONTENT".toByteArray())
            fileDao.upsertAll(listOf(a, b, unique))

            val result = DeleteDuplicatesTool(context, fileDao).execute(emptyMap())
            val payload = payloadOf(result)
            assertEquals("一组两个文件，删一个", 1, (payload["deleted"] as JsonPrimitive).content.toInt())

            val leftInGroup =
                listOfNotNull(
                    fileDao.findByRelativePath(a.relativePath),
                    fileDao.findByRelativePath(b.relativePath),
                )
            assertEquals("每组必须恰好留一份", 1, leftInGroup.size)
            assertNotNull("不重复的文件一个都不许动", fileDao.findByRelativePath(unique.relativePath))
            val dir = CabinetManager.getCategoryDir(context, CabinetCategories.CAT_TEXTS)
            assertTrue("不重复的文件在磁盘上也要还在", File(dir, "keep-unique.txt").exists())
        }
}
