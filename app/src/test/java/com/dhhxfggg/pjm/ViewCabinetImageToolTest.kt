package com.dhhxfggg.pjm

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.db.AppDatabase
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.data.repository.FileRepositoryImpl
import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass
import com.dhhxfggg.pjm.domain.ai.tool.ViewCabinetImageTool
import com.dhhxfggg.pjm.domain.ai.tool.buildToolSpecs
import com.dhhxfggg.pjm.domain.util.CabinetPaths
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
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
 * 看图工具契约：schema 合法、动作类别正确、按路径取回真实图片字节。
 *
 * 用内存 Room + 真仓库 + 真图片文件，测的是真实取图路径，
 * 不靠永远成功的桩掩盖「工具改用了别的方法」。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ViewCabinetImageToolTest {
    private lateinit var db: AppDatabase
    private lateinit var repository: FileRepositoryImpl
    private lateinit var tool: ViewCabinetImageTool
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db =
            Room
                .inMemoryDatabaseBuilder(context, AppDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        repository = FileRepositoryImpl(context, db.fileDao(), db.takeoverJobDao())
        tool = ViewCabinetImageTool(context, repository)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun schema_isUsableWithArrayAndCount() {
        val entries = Json.parseToJsonElement(buildToolSpecs(listOf(tool))).jsonArray
        assertEquals(1, entries.size)
        val parameters = entries[0].jsonObject["function"]!!.jsonObject["parameters"]!!.jsonObject
        val props = parameters["properties"]!!.jsonObject
        val pathsProp = props["paths"]!!.jsonObject
        assertEquals("array", pathsProp["type"]!!.jsonPrimitive.content)
        val itemsType = pathsProp["items"]!!.jsonObject["type"]!!.jsonPrimitive.content
        assertEquals("string", itemsType)
        assertEquals("integer", props["count"]!!.jsonObject["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun actionClass_isReadContent() {
        assertEquals(AiActionClass.READ_CONTENT, tool.actionClass)
    }

    @Test
    fun byPath_readsImageBytesIntoEnvelope() =
        runBlocking {
            val entity =
                FileEntity(
                    relativePath = "images/tiny.png",
                    name = "tiny.png",
                    size = TINY_PNG.size.toLong(),
                    category = "images",
                    lastModified = 1_700_000_000_000,
                    isImage = true,
                    extension = "png",
                    contentHash = null,
                )
            db.fileDao().upsertAll(listOf(entity))
            val file = CabinetPaths.getFileFromEntity(context, entity)
            file.parentFile?.mkdirs()
            file.writeBytes(TINY_PNG)

            val result =
                tool.execute(
                    mapOf("paths" to JsonArray(listOf(JsonPrimitive(entity.relativePath)))),
                )

            assertTrue(result is ToolEnvelope.Ok)
            val ok = result as ToolEnvelope.Ok
            assertEquals(1, ok.images.size)
            assertEquals("image/png", ok.images[0].mimeType)
            assertTrue(ok.images[0].bytes.isNotEmpty())
        }

    @Test
    fun nonImageCategory_isIgnored() =
        runBlocking {
            val entity =
                FileEntity(
                    relativePath = "videos/clip.mp4",
                    name = "clip.mp4",
                    size = 2048L,
                    category = "videos",
                    lastModified = 1_700_000_000_000,
                    isImage = false,
                    extension = "mp4",
                    contentHash = null,
                )
            db.fileDao().upsertAll(listOf(entity))

            val result =
                tool.execute(
                    mapOf("paths" to JsonArray(listOf(JsonPrimitive(entity.relativePath)))),
                )

            assertTrue(result is ToolEnvelope.Error)
        }

    @Test
    fun missingFile_reportsMissingNotOversize() =
        runBlocking {
            // 库里登记了、但磁盘上没有：反馈必须说「不存在」，
            // 不能说成「体积过大」—— 两者对用户是完全不同的下一步
            val entity =
                FileEntity(
                    relativePath = "images/gone.png",
                    name = "gone.png",
                    size = TINY_PNG.size.toLong(),
                    category = "images",
                    lastModified = 1_700_000_000_000,
                    isImage = true,
                    extension = "png",
                    contentHash = null,
                )
            db.fileDao().upsertAll(listOf(entity))

            val result =
                tool.execute(
                    mapOf("paths" to JsonArray(listOf(JsonPrimitive(entity.relativePath)))),
                )

            assertTrue(result is ToolEnvelope.Error)
            val message = (result as ToolEnvelope.Error).message
            assertTrue("应说明文件不存在：$message", message.contains("不存在"))
            assertTrue("不应误报体积问题：$message", !message.contains("体积过大"))
        }

    @Test
    fun oversizedFile_isSkippedInsteadOfReadWhole() =
        runBlocking {
            // 超过读取上限的图必须**不读进内存**就放弃。
            // 硬读的后果是进程 OOM，用户看到的是「AI 看图崩了」。
            val entity =
                FileEntity(
                    relativePath = "images/huge.png",
                    name = "huge.png",
                    size = HUGE_SIZE,
                    category = "images",
                    lastModified = 1_700_000_000_000,
                    isImage = true,
                    extension = "png",
                    contentHash = null,
                )
            db.fileDao().upsertAll(listOf(entity))
            val file = CabinetPaths.getFileFromEntity(context, entity)
            file.parentFile?.mkdirs()
            // 用 setLength 造假大小，不真的写 24MB —— 测的是「按大小放弃」这个判断
            java.io.RandomAccessFile(file, "rw").use { it.setLength(HUGE_SIZE) }

            val result =
                tool.execute(
                    mapOf("paths" to JsonArray(listOf(JsonPrimitive(entity.relativePath)))),
                )

            assertTrue(result is ToolEnvelope.Error)
            val message = (result as ToolEnvelope.Error).message
            assertTrue("应说明体积过大：$message", message.contains("体积过大"))
        }

    companion object {
        // 1x1 透明 PNG（base64 解码，避免手写字节数组）
        private val TINY_PNG =
            android.util.Base64.decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8DwHwAFAAH/q842iQAAAABJRU5ErkJggg==",
                android.util.Base64.DEFAULT,
            )

        /** 大于 ImageBytes 的读取上限（24MB），但不必真的占这么多内存 */
        private const val HUGE_SIZE = 25L * 1024 * 1024
    }
}
