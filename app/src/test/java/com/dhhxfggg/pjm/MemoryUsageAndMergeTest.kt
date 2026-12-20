package com.dhhxfggg.pjm

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.db.AppDatabase
import com.dhhxfggg.pjm.domain.ai.ChatContextProvider
import com.dhhxfggg.pjm.domain.ai.memory.AiMemorySettings
import com.dhhxfggg.pjm.domain.ai.memory.MemoryBook
import com.dhhxfggg.pjm.domain.ai.memory.MemoryEntry
import com.dhhxfggg.pjm.domain.ai.memory.MemoryPrompt
import com.dhhxfggg.pjm.domain.ai.memory.MemoryStore
import kotlinx.coroutines.runBlocking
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
 * 记忆召回必须回写使用统计；记忆合并必须确定性且按同 id 取新。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MemoryUsageAndMergeTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private lateinit var db: AppDatabase

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun recalledMemoryUsageIsRecordedWhenInjected() =
        runBlocking {
            val store = MemoryStore(context)
            store.addEntry("用户喜欢喝拿铁", importance = 4, now = 1_000L)
            // 后两条都很长：注入块 240 token 的预算放不下三条，被裁掉的不应计入使用
            store.addEntry("用户在做 PJM 安卓应用。".repeat(40), importance = 1, now = 2_000L)
            store.addEntry("用户住在杭州西湖区。".repeat(40), importance = 1, now = 2_000L)
            store.saveSettings(AiMemorySettings(masterEnabled = true))
            val provider =
                ChatContextProvider(
                    memoryStore = store,
                    knowledgeStore =
                        com.dhhxfggg.pjm.domain.ai.knowledge
                            .KnowledgeStore(context),
                    semanticRetrieval = semanticRetrievalForTest(context),
                )
            val blocks = provider.blocks("推荐一杯拿铁吧")
            assertTrue("记忆应被注入", blocks.any { it.contains("拿铁") })
            val after = store.load().entries.associateBy { it.text }
            val latte = after.getValue("用户喜欢喝拿铁")
            assertTrue("被注入的记忆必须记录使用次数", latte.useCount >= 1)
            assertTrue("被注入的记忆必须更新最近使用时间", latte.lastUsedAt >= 2_000L)
            // 被预算裁掉的记忆不应被计入：只有实际出现在注入块里的条目才算使用过
            val injected = blocks.joinToString("\n")
            for (entry in after.values) {
                if (injected.contains(entry.text)) {
                    assertTrue("进入注入块的记忆必须记使用: ${entry.text.take(10)}", entry.useCount >= 1)
                } else {
                    assertEquals("没有进注入块的记忆不应记使用: ${entry.text.take(10)}", 0, entry.useCount)
                }
            }
            assertTrue("至少有一条记忆被预算裁掉（测试前提）", after.values.any { !injected.contains(it.text) })
        }

    @Test
    fun renderSelectingReportsOnlyKeptEntries() {
        val entries =
            listOf(
                MemoryEntry(id = "a", text = "短记忆", importance = 4, createdAt = 1L),
                MemoryEntry(id = "b", text = "很长的记忆".repeat(80), importance = 1, createdAt = 1L),
            )
        val rendered = MemoryPrompt.renderSelecting("", entries, maxTokens = 120)
        assertNotNull(rendered.block)
        assertEquals(listOf("a"), rendered.keptIds)
    }

    @Test
    fun mergeSameIdKeepsNewerContentAndDeterministicOverflow() =
        runBlocking {
            val store = MemoryStore(context)
            store.addEntry("本地旧版内容", importance = 2, now = 1_000L)
            val local = store.load().entries.single()
            val newer = local.copy(createdAt = 5_000L, importance = 4)
            store.merge(MemoryBook(entries = listOf(newer)), archiveOverflow = false)
            val merged = store.load().entries
            assertEquals(1, merged.size)
            assertEquals("同 id 应取较新的一份（createdAt 更新者）", 5_000L, merged.single().createdAt)
            assertEquals("同 id 取新后重要度跟随新版", 4, merged.single().importance)
        }

    @Test
    fun mergeOverCapIsDeterministic() =
        runBlocking {
            val store = MemoryStore(context)
            val imported =
                (1..510).map { i ->
                    MemoryEntry(id = "id-$i", text = "记忆条目编号 $i 的内容", importance = 3, createdAt = i.toLong())
                }
            val overflow1 = store.merge(MemoryBook(entries = imported), archiveOverflow = false)
            val kept1 = store.load().entries.map { it.id }
            assertEquals("热记忆上限 500", 500, kept1.size)
            assertEquals(10, overflow1.size)
            // 高分/新的优先保留：createdAt 最大的 500 条在热库，最旧的 10 条进溢出
            assertTrue(kept1.containsAll((11..510).map { "id-$it" }))
            assertEquals((1..10).map { "id-$it" }.toSet(), overflow1.map { it.id }.toSet())
        }
}
