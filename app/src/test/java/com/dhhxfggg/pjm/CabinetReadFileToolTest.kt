package com.dhhxfggg.pjm

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.db.AppDatabase
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.data.repository.FileRepositoryImpl
import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.ai.tool.CabinetReadFileTool
import com.dhhxfggg.pjm.domain.util.CabinetPaths
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 读文本工具的契约：能翻页、会说清楚自己只给了哪一段。
 *
 * ### 为什么「翻页」是契约而不是加分项
 * 工具单次最多返回 4000 字符。没有 offset 的话，一个 1 MB 的日志对模型来说
 * 就等于读不了 —— 它只能看到开头，然后回一句「文件太长」。
 * 有界输出必须配一条取回后续内容的路，否则只是把问题推给模型。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CabinetReadFileToolTest {
    private lateinit var db: AppDatabase
    private lateinit var tool: CabinetReadFileTool
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db =
            Room
                .inMemoryDatabaseBuilder(context, AppDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        val repository = FileRepositoryImpl(context, db.fileDao(), db.takeoverJobDao())
        tool = CabinetReadFileTool(context, repository)
    }

    @After
    fun tearDown() {
        db.close()
    }

    /** 在库里登记一个文本文件，并把内容真写进资源柜目录 */
    private suspend fun storedTextFile(
        relativePath: String,
        content: String,
    ): FileEntity {
        val entity =
            FileEntity(
                relativePath = relativePath,
                name = relativePath.substringAfterLast('/'),
                size = content.toByteArray().size.toLong(),
                category = "texts",
                lastModified = 1_700_000_000_000,
                isImage = false,
                extension = "txt",
                contentHash = null,
            )
        db.fileDao().upsertAll(listOf(entity))
        val file = CabinetPaths.getFileFromEntity(context, entity)
        file.parentFile?.mkdirs()
        file.writeText(content, Charsets.UTF_8)
        return entity
    }

    private fun okPayload(result: ToolEnvelope): JsonObject {
        assertTrue("应该是成功信封，实际：$result", result is ToolEnvelope.Ok)
        return (result as ToolEnvelope.Ok).payload.jsonObject
    }

    @Test
    fun offset_readsFromTheRequestedPosition() =
        runBlocking {
            val text = (1..300).joinToString("") { "第$it 行内容\n" }
            val entity = storedTextFile("texts/long.txt", text)

            val payload =
                okPayload(
                    tool.execute(
                        mapOf(
                            "path" to JsonPrimitive(entity.relativePath),
                            "maxChars" to JsonPrimitive(1000),
                            "offset" to JsonPrimitive(20),
                        ),
                    ),
                )

            assertEquals(20, payload["offset"]!!.jsonPrimitive.int)
            assertEquals(text.length, payload["totalChars"]!!.jsonPrimitive.int)
            assertEquals(text.substring(20, 1020), payload["content"]!!.jsonPrimitive.content)
            assertEquals(1000, payload["returnedChars"]!!.jsonPrimitive.int)
            assertEquals("后面还有内容，必须如实标注", true, payload["truncated"]!!.jsonPrimitive.content.toBoolean())
        }

    @Test
    fun defaultOffset_readsFromTheBeginning() =
        runBlocking {
            val text = "开头这一段".repeat(200)
            val entity = storedTextFile("texts/head.txt", text)

            val payload = okPayload(tool.execute(mapOf("path" to JsonPrimitive(entity.relativePath))))

            assertEquals(0, payload["offset"]!!.jsonPrimitive.int)
            assertEquals(text.take(4000), payload["content"]!!.jsonPrimitive.content)
        }

    @Test
    fun offsetPastTheEnd_isAnExplicitError() =
        runBlocking {
            // 不报错而是返回空串的话，模型会以为「文件读完了」，
            // 而真实情况是它自己把 offset 算错了。
            val entity = storedTextFile("texts/short.txt", "短文件")

            val result =
                tool.execute(
                    mapOf(
                        "path" to JsonPrimitive(entity.relativePath),
                        "offset" to JsonPrimitive(999),
                    ),
                )

            assertTrue("offset 越界必须报错而不是返回空内容", result is ToolEnvelope.Error)
        }
}
