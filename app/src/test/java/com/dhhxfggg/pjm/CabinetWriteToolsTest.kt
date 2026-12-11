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
import com.dhhxfggg.pjm.domain.ai.tool.AiTool
import com.dhhxfggg.pjm.domain.ai.tool.CabinetDeleteTool
import com.dhhxfggg.pjm.domain.ai.tool.CabinetRenameTool
import com.dhhxfggg.pjm.domain.ai.tool.RandomImageTool
import com.dhhxfggg.pjm.domain.ai.tool.buildToolSpecs
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 写类工具的契约测试。
 *
 * ### 为什么这组断言必须有
 *
 * 这三个工具是 AI 唯一能**改变用户数据**的入口。它们有两种很安静的失败方式：
 * schema 写错 → 模型根本不调工具；校验写漏 → 模型删错文件。
 * 两种都不抛异常、不红测试，只是「看起来能用」。
 *
 * 所以这里逐条钉住：
 *  1. 参数 schema 是合法 JSON、必填项完整（模型照着能填对）；
 *  2. 动用户数据前必须校验（名字不匹配就拒绝，不是「尽力而为」）；
 *  3. 动作类别正确（类别错了闸门就不会问人，删文件会静默执行）。
 *
 * ### 为什么用真仓库而不是假实现
 * `FileRepository` 有二十多个成员，手写假实现要么漏（编译失败）、
 * 要么写个永远抛错的桩 —— 后者会掩盖「工具改用了别的方法」这种回归。
 * 用内存 Room + 真 [FileRepositoryImpl]，测的是**真实查询路径**。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CabinetWriteToolsTest {
    private lateinit var db: AppDatabase
    private lateinit var repository: FileRepositoryImpl

    private val category = "images"

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        db =
            Room
                .inMemoryDatabaseBuilder(context, AppDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        repository = FileRepositoryImpl(context, db.fileDao(), db.takeoverJobDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun entity(
        name: String,
        cat: String = category,
    ) = FileEntity(
        relativePath = "$cat/$name",
        name = name,
        size = 2048L,
        category = cat,
        lastModified = 1_700_000_000_000,
        isImage = cat == "images",
        extension = if (cat == "images") "png" else "mp4",
        contentHash = null,
        importedAt = 1_700_000_000_000,
    )

    private suspend fun seed(vararg entities: FileEntity) {
        db.fileDao().upsertAll(entities.toList())
    }

    // ---- 1. schema 契约：三个工具的清单都能被模型正常使用 ----

    @Test
    fun allWriteTools_haveUsableSchemas() {
        val tools: List<AiTool> =
            listOf(
                CabinetRenameTool(repository),
                CabinetDeleteTool(repository),
                RandomImageTool(repository),
            )
        val entries = Json.parseToJsonElement(buildToolSpecs(tools)).jsonArray
        assertEquals(tools.size, entries.size)

        // 清单**按名字排序**（稳定前缀，见 buildToolSpecs），所以按名字配对，不按位置。
        val byName =
            entries.associate { entry ->
                val function = entry.jsonObject["function"]!!.jsonObject
                function["name"]!!.jsonPrimitive.content to function
            }
        assertEquals("每个工具都要出现且只出现一次", tools.map { it.name }.toSet(), byName.keys)

        tools.forEach { tool ->
            val function = byName[tool.name]!!
            assertTrue("${tool.name} 必须有说明", function["description"]!!.jsonPrimitive.content.isNotBlank())
            val params = function["parameters"]!!.jsonObject
            assertEquals("${tool.name} 的参数必须是 object", "object", params["type"]!!.jsonPrimitive.content)
            assertNotNull("${tool.name} 必须有 properties 段", params["properties"])
        }
    }

    @Test
    fun writeTools_declareTheActionClassThatActuallyAsksTheUser() {
        // 类别错了闸门就不会问人：DELETE 被标成 READ_META 的话，
        // 删文件会静默执行 —— 这是本测试要挡住的错法。
        assertEquals(AiActionClass.WRITE_CONTENT, CabinetRenameTool(repository).actionClass)
        assertEquals(AiActionClass.DELETE, CabinetDeleteTool(repository).actionClass)
        assertEquals(AiActionClass.READ_META, RandomImageTool(repository).actionClass)
    }

    // ---- 2. 删除：名字核对是硬校验 ----

    @Test
    fun delete_rejectsWhenConfirmedNameDoesNotMatch() =
        runBlocking {
            seed(entity("海边日落.png"))
            val path = "$category/海边日落.png"

            val result =
                CabinetDeleteTool(repository).execute(
                    mapOf(
                        "path" to JsonPrimitive(path),
                        "confirmedName" to JsonPrimitive("另一个文件.png"),
                    ),
                )
            assertTrue("名字不匹配时必须报错", result is ToolEnvelope.Error)
            // 关键：不能"报了错但已经删了"
            assertNotNull("名字不匹配时文件必须还在", repository.getFileByPath(path))
        }

    @Test
    fun delete_succeedsOnlyWhenNameMatches() =
        runBlocking {
            seed(entity("海边日落.png"))
            val path = "$category/海边日落.png"

            val result =
                CabinetDeleteTool(repository).execute(
                    mapOf(
                        "path" to JsonPrimitive(path),
                        "confirmedName" to JsonPrimitive("海边日落.png"),
                    ),
                )
            assertTrue(result is ToolEnvelope.Ok)
            assertEquals("文件应已被删除", null, repository.getFileByPath(path))
        }

    @Test
    fun delete_rejectsUnknownPath() =
        runBlocking {
            val result =
                CabinetDeleteTool(repository).execute(
                    mapOf(
                        "path" to JsonPrimitive("$category/nope.png"),
                        "confirmedName" to JsonPrimitive("nope.png"),
                    ),
                )
            assertTrue(result is ToolEnvelope.Error)
        }

    @Test
    fun delete_requiresBothArguments() =
        runBlocking {
            seed(entity("海边日落.png"))
            val path = "$category/海边日落.png"
            val tool = CabinetDeleteTool(repository)

            assertTrue("缺 path 必须报错", tool.execute(mapOf("confirmedName" to JsonPrimitive("x"))) is ToolEnvelope.Error)
            // 缺 confirmedName —— 这道校验不能省，否则等于没有二次核对
            assertTrue("缺 confirmedName 必须报错", tool.execute(mapOf("path" to JsonPrimitive(path))) is ToolEnvelope.Error)
            assertNotNull("以上都没有真删", repository.getFileByPath(path))
        }

    // ---- 3. 改名：只改显示名，不碰磁盘文件名 ----

    @Test
    fun rename_updatesDisplayNameAndReportsOldValue() =
        runBlocking {
            seed(entity("海边日落.png"))
            val path = "$category/海边日落.png"

            val result =
                CabinetRenameTool(repository).execute(
                    mapOf(
                        "path" to JsonPrimitive(path),
                        // 模型常把值包在空白里，原样写进去会得到看不见的首尾空格
                        "newName" to JsonPrimitive("  新名字.png  "),
                    ),
                )
            assertTrue(result is ToolEnvelope.Ok)
            val payload = (result as ToolEnvelope.Ok).payload.jsonObject
            assertEquals("海边日落.png", payload["oldName"]!!.jsonPrimitive.content)
            assertEquals("新名字.png", payload["newName"]!!.jsonPrimitive.content)
            assertEquals("新名字.png", repository.getFileByPath(path)!!.name)
        }

    @Test
    fun rename_rejectsBlankNewName() =
        runBlocking {
            seed(entity("海边日落.png"))
            val path = "$category/海边日落.png"

            val result =
                CabinetRenameTool(repository).execute(
                    mapOf(
                        "path" to JsonPrimitive(path),
                        "newName" to JsonPrimitive("   "),
                    ),
                )
            assertTrue("空的显示名会让条目在列表里变成一行空白", result is ToolEnvelope.Error)
            assertEquals("海边日落.png", repository.getFileByPath(path)!!.name)
        }

    @Test
    fun rename_rejectsUnknownPath() =
        runBlocking {
            val result =
                CabinetRenameTool(repository).execute(
                    mapOf(
                        "path" to JsonPrimitive("$category/nope.png"),
                        "newName" to JsonPrimitive("x.png"),
                    ),
                )
            assertTrue(result is ToolEnvelope.Error)
        }

    // ---- 4. 随机图：只返回引用，不读内容 ----

    @Test
    fun randomImage_returnsReferenceNotContent() =
        runBlocking {
            seed(entity("海边日落.png"))
            val result = RandomImageTool(repository).execute(emptyMap())

            assertTrue(result is ToolEnvelope.Ok)
            val payload = (result as ToolEnvelope.Ok).payload.jsonObject
            assertEquals("false", payload["empty"]!!.jsonPrimitive.content)
            val file = payload["files"]!!.jsonArray.single().jsonObject
            assertEquals("海边日落.png", file["name"]!!.jsonPrimitive.content)
            assertEquals("$category/海边日落.png", file["path"]!!.jsonPrimitive.content)

            // 关键：载荷里不能出现图片字节/Base64 —— 那会把 token 账单打爆，
            // 而且模型并不需要「看懂」图片才能把图发给用户。
            val text = result.text
            assertTrue("不能把图片内容塞进上下文", !text.contains("base64", ignoreCase = true))
            assertTrue("载荷必须短", text.length < 1000)
        }

    @Test
    fun randomImage_reportsEmptyLibraryInsteadOfFailing() =
        runBlocking {
            val result = RandomImageTool(repository).execute(emptyMap())
            // 空库不是错误：这是「没有图」这个事实，模型应据此如实回答用户
            assertTrue(result is ToolEnvelope.Ok)
            val payload = (result as ToolEnvelope.Ok).payload.jsonObject
            assertEquals("true", payload["empty"]!!.jsonPrimitive.content)
        }

    @Test
    fun randomImage_respectsRequestedCategory() =
        runBlocking {
            seed(
                entity("海边日落.png"),
                entity("旅行.mp4", cat = "videos"),
            )
            val result =
                RandomImageTool(repository).execute(
                    mapOf("category" to JsonPrimitive("videos")),
                )
            assertTrue(result is ToolEnvelope.Ok)
            val payload = (result as ToolEnvelope.Ok).payload.jsonObject
            val file = payload["files"]!!.jsonArray.single().jsonObject
            assertEquals("传了分类就必须只在该分类里挑", "videos", file["category"]!!.jsonPrimitive.content)
        }
}
