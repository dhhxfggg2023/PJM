package com.dhhxfggg.pjm

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.data.repository.FileRepository
import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.ai.tool.BookSummaryTool
import com.dhhxfggg.pjm.domain.util.CabinetPaths
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

/**
 * get_book_summary 的 path 契约：只接受库内相对路径，不回退按显示名命中另一条实体。
 *
 * 免审键按实体 relativePath 记账；若执行端还允许按显示名回退，改名/同名新增后会读到别的文件。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BookSummaryPathSecurityTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val realFile = CabinetPaths.getFileByRelativePath(context, "books/real.txt")
        realFile.parentFile?.mkdirs()
        realFile.writeText("第一章 开始\n这是 books/real.txt 的真实正文内容。\n第二段继续补充足够文本。\n", Charsets.UTF_8)
    }

    private fun entity(
        relativePath: String,
        name: String,
    ) = FileEntity(
        relativePath = relativePath,
        name = name,
        size = 64L,
        category = "texts",
        lastModified = 1_700_000_000_000L,
        isImage = false,
        extension = "txt",
        contentHash = null,
    )

    private fun repositoryOf(files: List<FileEntity>): FileRepository =
        Proxy.newProxyInstance(
            FileRepository::class.java.classLoader,
            arrayOf(FileRepository::class.java),
        ) { _, method, methodArgs ->
            when (method.name) {
                "getFileByPath" -> files.firstOrNull { it.relativePath == methodArgs?.get(0) }
                "getFileByName" -> files.firstOrNull { it.name == methodArgs?.get(0) }
                else -> throw UnsupportedOperationException(method.name)
            }
        } as FileRepository

    @Test
    fun canonicalRelativePathLoadsBookSummary() =
        runBlocking {
            val repo = repositoryOf(listOf(entity("books/real.txt", "alias-only")))
            val result = BookSummaryTool(context, repo).execute(mapOf("path" to JsonPrimitive("books/real.txt")))
            assertTrue("库内相对路径必须能解析到真实文件并返回摘要，实际：$result", result is ToolEnvelope.Ok)
        }

    @Test
    fun displayNamePathMustNotFallBackToFileName() =
        runBlocking {
            val repo =
                repositoryOf(
                    listOf(
                        entity("books/real.txt", "alias-only"),
                        entity("books/other.txt", "other.txt"),
                    ),
                )
            val result = BookSummaryTool(context, repo).execute(mapOf("path" to JsonPrimitive("alias-only")))
            assertTrue("传显示名而不是库内相对路径时必须返回 Error，实际：$result", result is ToolEnvelope.Error)
        }

    @Test
    fun missingOrConflictingPathReturnsError() =
        runBlocking {
            val repo = repositoryOf(listOf(entity("books/real.txt", "alias-only")))
            val tool = BookSummaryTool(context, repo)
            val nameOnly = tool.execute(mapOf("name" to JsonPrimitive("alias-only")))
            assertTrue("只传 name 不给 path 必须返回 Error，实际：$nameOnly", nameOnly is ToolEnvelope.Error)
            val conflict =
                tool.execute(
                    mapOf("path" to JsonPrimitive("books/real.txt"), "name" to JsonPrimitive("other.txt")),
                )
            assertTrue("path 与 name 冲突必须返回 Error，实际：$conflict", conflict is ToolEnvelope.Error)
        }
}
