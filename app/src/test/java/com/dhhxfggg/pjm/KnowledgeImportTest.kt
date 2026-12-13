package com.dhhxfggg.pjm

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.ai.AiProviderStore
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeImportFailure
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeImportOutcome
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeImporter
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeLimits
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeStore
import com.dhhxfggg.pjm.domain.ai.search.PageFetcher
import com.dhhxfggg.pjm.domain.ai.search.SearchAccessResolver
import com.dhhxfggg.pjm.domain.ai.search.SearchSettingsStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 导入链路：文件 → 正文 → 资料。
 *
 * 网页那一半要用真实网络桩，见 [KnowledgeWebImportTest]；
 * 这里守住「文件变成资料」这一段：格式判定、标题取哪来、超长怎么办、坏链接不联网。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class KnowledgeImportTest {
    private lateinit var context: Context
    private lateinit var store: KnowledgeStore
    private lateinit var importer: KnowledgeImporter

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        store = KnowledgeStore(context)
        // 导入文件不会碰网络，但构造 KnowledgeImporter 需要一个 PageFetcher
        val fetcher =
            PageFetcher(
                SearchAccessResolver(context, SearchSettingsStore(context), AiProviderStore(context)),
            )
        importer = KnowledgeImporter(context, store, fetcher)
    }

    @Test
    fun markdownFileBecomesDocument() =
        runBlocking {
            val file = File(context.cacheDir, "note_" + System.nanoTime() + ".md")
            file.writeText("# 我的笔记\n\n第一段内容，讲的是知识库。\n\n第二段内容，讲的是检索。", Charsets.UTF_8)

            val outcome = importer.importFile(Uri.fromFile(file))

            assertTrue("outcome=" + outcome, outcome is KnowledgeImportOutcome.Success)
            val doc = (outcome as KnowledgeImportOutcome.Success).doc
            // 有标题样式时用文档自己的标题，而不是文件名
            assertEquals("我的笔记", doc.title)
            assertEquals("file", doc.source)
            assertTrue(doc.chunkCount >= 1)
            assertTrue(doc.charCount > 0)
            assertEquals(listOf(doc.id), store.load().map { it.id })
        }

    @Test
    fun pdfIsRejectedWithoutReadingIt() =
        runBlocking {
            val file = File(context.cacheDir, "book_" + System.nanoTime() + ".pdf")
            file.writeBytes(ByteArray(64) { 0x25 })

            val outcome = importer.importFile(Uri.fromFile(file))

            assertEquals(
                KnowledgeImportFailure.UNSUPPORTED_FORMAT,
                (outcome as KnowledgeImportOutcome.Failure).reason,
            )
            // 没读进去，自然也不该留下任何资料
            assertTrue(store.load().isEmpty())
        }

    /**
     * 超长正文截断而不是拒绝。
     *
     * 截断之后必须**说出来**：资料上留 truncated 标记，
     * 否则用户会以为整本书都在库里，而实际只有前 40 万字。
     */
    @Test
    fun oversizedTextIsTruncatedAndFlagged() =
        runBlocking {
            val text = "这是一段很长的资料。".repeat(KnowledgeLimits.MAX_CHARS / 5 + 500)

            val outcome = importer.importText("很长的书", text)

            assertTrue(outcome is KnowledgeImportOutcome.Success)
            val success = outcome as KnowledgeImportOutcome.Success
            assertTrue(success.truncated)
            assertTrue(success.doc.charCount <= KnowledgeLimits.MAX_CHARS)
            assertTrue(success.doc.truncated)
            assertTrue(store.load().single().truncated)
        }

    @Test
    fun blankTextProducesNothing() =
        runBlocking {
            val outcome = importer.importText("空", "   \n\n  ")
            assertEquals(
                KnowledgeImportFailure.EMPTY,
                (outcome as KnowledgeImportOutcome.Failure).reason,
            )
            assertTrue(store.load().isEmpty())
        }

    /** 不合法的链接**连网络都不碰**：拦在地址判定这一层 */
    @Test
    fun invalidLinkFailsWithoutNetwork() =
        runBlocking {
            listOf("ftp://example.com/a", "http://127.0.0.1/x", "not a url").forEach { raw ->
                val outcome = importer.importUrl(raw)
                assertEquals(raw, KnowledgeImportFailure.BAD_URL, (outcome as KnowledgeImportOutcome.Failure).reason)
            }
            assertTrue(store.load().isEmpty())
        }

    @Test
    fun missingFileReportsUnreadable() =
        runBlocking {
            val outcome = importer.importFile(Uri.fromFile(File(context.cacheDir, "nope_" + System.nanoTime() + ".txt")))
            assertEquals(
                KnowledgeImportFailure.UNREADABLE,
                (outcome as KnowledgeImportOutcome.Failure).reason,
            )
            assertNull(store.load().firstOrNull())
        }
}
