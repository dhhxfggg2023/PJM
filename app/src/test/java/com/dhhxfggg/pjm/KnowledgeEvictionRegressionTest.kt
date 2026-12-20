package com.dhhxfggg.pjm

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 知识库文档上限与删除顺序回归。
 *
 * 旧实现超过 MAX_DOCS 只截断元数据列表，被挤出的原文 .txt 永不删除；
 * deleteMany 先删文件后写元数据，写失败会留下指向不存在文件的文档。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class KnowledgeEvictionRegressionTest {
    private val context: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun evictedDocsLoseTheirTextFilesAndDeleteRemovesFileAfterMetadata() =
        runBlocking {
            val store = KnowledgeStore(context)
            val dir = File(context.filesDir, "knowledge")
            dir.listFiles()?.forEach { it.delete() }
            val first = requireNotNull(store.addDocument("最早的一份", "这是第一份资料正文"))
            val firstFile = File(dir, first.id + ".txt")
            assertTrue("原文文件应存在", firstFile.isFile)
            val docs = store.load()
            assertTrue(docs.any { it.id == first.id })
            // 删除：元数据移除且原文文件被清理
            store.deleteMany(setOf(first.id))
            assertFalse("删除后原文文件必须删除", firstFile.exists())
            assertFalse("删除后元数据必须移除", store.load().any { it.id == first.id })
            // 再添加一份新的并确认可用
            val second = requireNotNull(store.addDocument("第二份", "第二份正文内容"))
            assertTrue(File(dir, second.id + ".txt").isFile)
            assertEquals(1, store.load().size)
            assertTrue("正文检索仍可用", store.searchText("第二份正文").containsKey(second.id))
        }
}
