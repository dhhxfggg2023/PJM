package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeDoc
import com.dhhxfggg.pjm.domain.ai.memory.MemoryEntry
import com.dhhxfggg.pjm.ui.screen.KnowledgeFilter
import com.dhhxfggg.pjm.ui.screen.KnowledgeSort
import com.dhhxfggg.pjm.ui.screen.MemoryFilter
import com.dhhxfggg.pjm.ui.screen.MemorySort
import com.dhhxfggg.pjm.ui.screen.queryKnowledge
import com.dhhxfggg.pjm.ui.screen.queryMemories
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 记忆 / 知识库列表的搜索、筛选、排序。
 *
 * ### 防的是什么
 * 这两个列表的数据量可以到几百条。规则一旦写错，表现不是崩溃，
 * 而是「搜不到明明存在的条目」或「置顶项排到了后面」——
 * 用户会以为数据丢了、或置顶没生效。纯函数测试能把这些规则钉住。
 */
class AiLibraryQueryTest {
    private fun memory(
        id: String,
        text: String,
        importance: Int = 3,
        pinned: Boolean = false,
        createdAt: Long = 0L,
        useCount: Int = 0,
    ) = MemoryEntry(
        id = id,
        text = text,
        importance = importance,
        pinned = pinned,
        createdAt = createdAt,
        useCount = useCount,
    )

    private fun doc(
        id: String,
        title: String,
        enabled: Boolean = true,
        truncated: Boolean = false,
        charCount: Int = 100,
        createdAt: Long = 0L,
    ) = KnowledgeDoc(
        id = id,
        title = title,
        enabled = enabled,
        truncated = truncated,
        charCount = charCount,
        createdAt = createdAt,
    )

    @Test
    fun memoryQueryMatchesTextCaseInsensitivelyAndIgnoresBlank() {
        val entries = listOf(memory("1", "住在北京"), memory("2", "喜欢 Blue 颜色"), memory("3", "在做 PJM"))

        assertEquals(3, queryMemories(entries, " ", MemoryFilter.All, MemorySort.Recent).size)
        assertEquals(listOf("1"), queryMemories(entries, "北京", MemoryFilter.All, MemorySort.Recent).map { it.id })
        assertEquals(listOf("2"), queryMemories(entries, "blue", MemoryFilter.All, MemorySort.Recent).map { it.id })
    }

    @Test
    fun memoryFilterSplitsAllPinnedAndUsed() {
        val entries =
            listOf(
                memory("1", "置顶", pinned = true),
                memory("2", "用过", useCount = 4),
                memory("3", "普通"),
            )

        assertEquals(3, queryMemories(entries, "", MemoryFilter.All, MemorySort.Recent).size)
        assertEquals(listOf("1"), queryMemories(entries, "", MemoryFilter.Pinned, MemorySort.Recent).map { it.id })
        assertEquals(listOf("2"), queryMemories(entries, "", MemoryFilter.Used, MemorySort.Recent).map { it.id })
    }

    @Test
    fun pinnedStaysFirstUnderEverySort() {
        val entries =
            listOf(
                memory("plainHigh", "普通但重要", importance = 5, createdAt = 99),
                memory("pinnedLow", "置顶但低分", importance = 1, pinned = true, createdAt = 1),
                memory("used", "常用", useCount = 20),
            )

        MemorySort.entries.forEach { sort ->
            val ids = queryMemories(entries, "", MemoryFilter.All, sort).map { it.id }
            assertEquals("排序 $sort 时置顶项必须仍排第一", "pinnedLow", ids.first())
        }
    }

    @Test
    fun memorySortsByImportanceUsageAndRecency() {
        val entries =
            listOf(
                memory("old", "旧", importance = 2, createdAt = 1, useCount = 1),
                memory("high", "重要", importance = 5, createdAt = 2, useCount = 2),
                memory("hot", "常用", importance = 3, createdAt = 3, useCount = 9),
            )

        assertEquals(
            listOf("high", "hot", "old"),
            queryMemories(entries, "", MemoryFilter.All, MemorySort.Importance).map { it.id },
        )
        assertEquals(
            listOf("hot", "high", "old"),
            queryMemories(entries, "", MemoryFilter.All, MemorySort.Usage).map { it.id },
        )
        assertEquals(
            listOf("hot", "high", "old"),
            queryMemories(entries, "", MemoryFilter.All, MemorySort.Recent).map { it.id },
        )
    }

    @Test
    fun knowledgeQueryByTitleAndFilters() {
        val docs =
            listOf(
                doc("a", "Kotlin 协程", enabled = true),
                doc("b", "Rust 所有权", enabled = false),
                doc("c", "Python 数据清洗", truncated = true),
            )

        assertEquals(listOf("a"), queryKnowledge(docs, "kotlin", KnowledgeFilter.All, KnowledgeSort.Recent).map { it.id })
        assertEquals(
            listOf("b"),
            queryKnowledge(docs, "", KnowledgeFilter.Disabled, KnowledgeSort.Recent).map { it.id },
        )
        assertEquals(
            listOf("c"),
            queryKnowledge(docs, "", KnowledgeFilter.Truncated, KnowledgeSort.Recent).map { it.id },
        )
        assertEquals(
            // c 只是被截断，仍然是启用状态，所以「启用」筛选应同时含 a 与 c
            listOf("a", "c"),
            queryKnowledge(docs, "", KnowledgeFilter.Enabled, KnowledgeSort.Recent).map { it.id },
        )
    }

    @Test
    fun knowledgeSortsByRecentTitleAndSize() {
        val docs =
            listOf(
                doc("small", "A small", charCount = 10, createdAt = 1),
                doc("large", "Z large", charCount = 900, createdAt = 2),
                doc("medium", "M medium", charCount = 100, createdAt = 3),
            )

        assertEquals(
            listOf("medium", "large", "small"),
            queryKnowledge(docs, "", KnowledgeFilter.All, KnowledgeSort.Recent).map { it.id },
        )
        assertEquals(
            listOf("small", "medium", "large"),
            queryKnowledge(docs, "", KnowledgeFilter.All, KnowledgeSort.Title).map { it.id },
        )
        assertEquals(
            listOf("large", "medium", "small"),
            queryKnowledge(docs, "", KnowledgeFilter.All, KnowledgeSort.Size).map { it.id },
        )
    }

    @Test
    fun unmatchedQueryReturnsEmptyInsteadOfEverything() {
        val docs = listOf(doc("a", "Kotlin"))
        assertTrue(queryKnowledge(docs, "不存在的标题", KnowledgeFilter.All, KnowledgeSort.Recent).isEmpty())
    }

    @Test
    fun fullTextMatchIdsAreIncludedEvenWhenTitleDoesNotMatch() {
        val docs = listOf(doc("a", "Kotlin 协程"), doc("b", "Rust 所有权"))

        val result =
            queryKnowledge(
                docs,
                "内存安全",
                KnowledgeFilter.All,
                KnowledgeSort.Recent,
                fullTextMatches = setOf("b"),
            )

        assertEquals(listOf("b"), result.map { it.id })
    }
}
