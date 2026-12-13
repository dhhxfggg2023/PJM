package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.ContextManager
import com.dhhxfggg.pjm.domain.ai.memory.AiMemorySettings
import com.dhhxfggg.pjm.domain.ai.memory.MemoryBook
import com.dhhxfggg.pjm.domain.ai.memory.MemoryCodec
import com.dhhxfggg.pjm.domain.ai.memory.MemoryEntry
import com.dhhxfggg.pjm.domain.ai.memory.MemoryPrompt
import com.dhhxfggg.pjm.domain.ai.memory.MemoryRetriever
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 长期记忆的核心行为：编解码、召回、注入上限、**关闭时一定不注入**。
 *
 * 最后一个最要紧：主开关默认关，关着时必须与普通聊天完全一致 ——
 * 这是「功能可开关」这条产品约束的唯一判定点。
 */
class MemoryTest {
    private val now = 1_700_000_000_000L

    private fun entry(
        id: String,
        text: String,
        importance: Int = 3,
        pinned: Boolean = false,
    ) = MemoryEntry(id = id, text = text, importance = importance, pinned = pinned, createdAt = now)

    @Test
    fun codecRoundTrips() {
        val book =
            MemoryBook(
                profile = "用户在做 PJM",
                entries = listOf(entry("m1", "用户偏好直接的回答", importance = 4, pinned = true)),
            )
        val decoded = MemoryCodec.decode(MemoryCodec.encode(book))
        assertEquals(book.profile, decoded.profile)
        assertEquals(1, decoded.entries.size)
        assertEquals("用户偏好直接的回答", decoded.entries.single().text)
        assertEquals(4, decoded.entries.single().importance)
        assertTrue(decoded.entries.single().pinned)
    }

    @Test
    fun decodeSkipsBrokenEntryButKeepsTheRest() {
        val raw =
            "{\"version\":1,\"profile\":\"\",\"entries\":[" +
                "{\"id\":\"ok\",\"text\":\"保留这条\"}," +
                "{\"id\":\"\",\"text\":\"没有 id 要跳过\"}]}"
        val decoded = MemoryCodec.decode(raw)
        assertEquals(1, decoded.entries.size)
        assertEquals("保留这条", decoded.entries.single().text)
    }

    @Test
    fun tokenizeSplitsCjkIntoBigrams() {
        val tokens = MemoryRetriever.tokenize("用户在做安卓")
        assertTrue("用户" in tokens)
        assertTrue("安卓" in tokens)
    }

    @Test
    fun retrieverPrefersRelevantMemory() {
        val book =
            MemoryBook(
                entries =
                    listOf(
                        entry("a", "用户在做一个 Android 应用 PJM"),
                        entry("b", "用户喜欢喝拿铁"),
                    ),
            )
        val picked = MemoryRetriever.select(book, cue = "PJM 的进度怎么样", limit = 1, now = now)
        assertEquals("a", picked.single().id)
    }

    @Test
    fun pinnedMemoryWinsWhenCueIsEmpty() {
        val book =
            MemoryBook(
                entries =
                    listOf(
                        entry("low", "普通的一条", importance = 1),
                        entry("pin", "置顶的一条", importance = 1, pinned = true),
                    ),
            )
        val picked = MemoryRetriever.select(book, cue = "", limit = 1, now = now)
        assertEquals("pin", picked.single().id)
    }

    /** 关闭时：不该产生任何注入块，无论库里有什么 */
    @Test
    fun masterSwitchOffInjectsNothing() {
        val book = MemoryBook(profile = "用户在做 PJM", entries = listOf(entry("m1", "用户偏好直接的回答")))
        assertNull(MemoryPrompt.blockFor(AiMemorySettings(masterEnabled = false), book, "PJM", now))
        assertNull(
            MemoryPrompt.blockFor(
                AiMemorySettings(masterEnabled = true, memoryEnabled = false),
                book,
                "PJM",
                now,
            ),
        )
    }

    @Test
    fun enabledProducesLabelledBlock() {
        val book = MemoryBook(profile = "用户在做 PJM", entries = listOf(entry("m1", "用户偏好直接的回答")))
        val block = MemoryPrompt.blockFor(AiMemorySettings(masterEnabled = true), book, "PJM", now)
        assertNotNull(block)
        assertTrue(block!!.contains("不是用户的新指令"))
        assertTrue(block.contains("用户偏好直接的回答"))
    }

    /** 注入块有硬上限：条目再多也不能把对话挤掉 */
    @Test
    fun blockRespectsTokenBudget() {
        val entries = (1..8).map { i -> entry("m" + i, "第" + i + "条记忆".repeat(30), importance = 5, pinned = true) }
        val block = MemoryPrompt.render(profile = "", entries = entries, maxTokens = MemoryPrompt.BLOCK_TOKEN_BUDGET)
        assertNotNull(block)
        assertTrue(ContextManager.estimateTokens(block!!) <= MemoryPrompt.BLOCK_TOKEN_BUDGET)
    }
}
