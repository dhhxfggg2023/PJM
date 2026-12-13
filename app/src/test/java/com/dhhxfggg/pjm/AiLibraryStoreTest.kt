package com.dhhxfggg.pjm

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeStore
import com.dhhxfggg.pjm.domain.ai.memory.MemoryArchive
import com.dhhxfggg.pjm.domain.ai.memory.MemoryStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 批量删除与知识库全文搜索。
 *
 * ### 防的是什么
 * 批量删除只允许动选中的 id —— 一次误删几百条记忆/资料是不可接受的；
 * 全文搜索必须能命中正文、而不是只命中标题，同时不能把单字查询也放大成
 * 整库扫描。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AiLibraryStoreTest {
    private val context: Application = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() =
        runBlocking {
            MemoryArchive.clear(context)
            val memory = MemoryStore(context)
            memory.deleteEntries(memory.load().entries.map { it.id })
            val knowledge = KnowledgeStore(context)
            knowledge.deleteMany(knowledge.load().map { it.id })
        }

    @After
    fun tearDown() = setUp()

    @Test
    fun batchMemoryDeleteRemovesOnlySelectedIds() =
        runBlocking {
            val store = MemoryStore(context)
            val first = store.addEntry("第一条")!!
            val second = store.addEntry("第二条")!!
            val third = store.addEntry("第三条")!!

            store.deleteEntries(listOf(first.id, third.id))

            assertEquals(listOf(second.id), store.load().entries.map { it.id })
        }

    @Test
    fun batchKnowledgeDeleteRemovesMetadataAndSourceFiles() =
        runBlocking {
            val store = KnowledgeStore(context)
            val first = store.addDocument("第一份", "正文一")!!
            val second = store.addDocument("第二份", "正文二")!!

            store.deleteMany(listOf(first.id))

            assertEquals(listOf(second.id), store.load().map { it.id })
            assertNull("被删资料的原文文件也应消失", store.textOf(first.id))
            assertNotNull("未选中的资料不能被误删", store.textOf(second.id))
        }

    @Test
    fun fullTextSearchFindsBodyTextAndReturnsSnippet() =
        runBlocking {
            val store = KnowledgeStore(context)
            val coffee = store.addDocument("咖啡笔记", "拿铁最好用全脂牛奶。\n第二行提到咖啡豆。")!!
            store.addDocument("菜谱", "番茄炒蛋：先炒蛋，再炒番茄。")

            val hits = store.searchText("咖啡豆")

            assertEquals(setOf(coffee.id), hits.keys)
            val snippet = hits.getValue(coffee.id)
            assertTrue("片段要包含命中词：$snippet", snippet.contains("咖啡豆"))
            assertTrue("片段不能带换行：$snippet", !snippet.contains('\n'))
        }

    @Test
    fun fullTextSearchIsCaseInsensitiveAndIgnoresSingleChar() =
        runBlocking {
            val store = KnowledgeStore(context)
            val doc = store.addDocument("Kotlin", "Coroutines run on dispatchers.")!!

            assertEquals(setOf(doc.id), store.searchText("coroutines").keys)
            assertTrue("单字查询不做全库扫描", store.searchText("c").isEmpty())
            assertTrue("没命中时返回空", store.searchText("不存在的词").isEmpty())
        }
}
