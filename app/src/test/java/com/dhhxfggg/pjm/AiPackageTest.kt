package com.dhhxfggg.pjm

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgePackage
import com.dhhxfggg.pjm.domain.ai.memory.MemoryArchive
import com.dhhxfggg.pjm.domain.ai.memory.MemoryBook
import com.dhhxfggg.pjm.domain.ai.memory.MemoryCodec
import com.dhhxfggg.pjm.domain.ai.memory.MemoryEntry
import com.dhhxfggg.pjm.domain.ai.memory.MemoryPackage
import com.dhhxfggg.pjm.domain.ai.memory.MemoryStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 记忆包 / 知识包 / 冷库。
 *
 * 这一组守的是**不丢数据**：热记忆满了之后挤出去的条目必须落进冷库、
 * 导出要连带带上它们、导入不能把别人的东西和你自己的混成一锅。
 * 这些错误都不会报错，只会安静地少几条。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AiPackageTest {
    private val context: Application = ApplicationProvider.getApplicationContext()

    private fun entry(
        id: String,
        text: String,
        importance: Int = 3,
        pinned: Boolean = false,
        createdAt: Long = 1L,
    ) = MemoryEntry(id = id, text = text, importance = importance, pinned = pinned, createdAt = createdAt)

    @Before
    fun setUp() =
        runBlocking {
            MemoryArchive.clear(context)
        }

    @Test
    fun memoryPackageRoundTripsEntriesAndArchive() {
        val book =
            MemoryBook(
                profile = "用户在做 PJM",
                entries = listOf(entry("m1", "偏好直接的回答", importance = 5, pinned = true)),
            )
        val archive = listOf(entry("a1", "很久以前的一条"))
        val text = MemoryPackage.encode(book, archive, exportedAt = 123L)

        val decoded = MemoryPackage.decode(text)
        assertNotNull(decoded)
        assertEquals("用户在做 PJM", decoded!!.book.profile)
        val onlyEntry = decoded.book.entries.single()
        assertEquals(5, onlyEntry.importance)
        assertTrue(onlyEntry.pinned)
        assertEquals(1, decoded.archive.size)
        assertEquals("很久以前的一条", decoded.archive.single().text)
        assertEquals(2, decoded.total)
    }

    @Test
    fun foreignOrVersionlessFileIsRejected() {
        // 本机存储那份格式没有 format 字段：它不是包，不能被当成空包导入
        val native = MemoryCodec.encode(MemoryBook(profile = "x"))
        assertNull(MemoryPackage.decode(native))
        assertNull(MemoryPackage.decode("{\"hello\":1}"))
        assertNull(MemoryPackage.decode("不是 JSON"))
        assertNull(MemoryPackage.decode(null))
        // 版本读不懂：拒绝，不猜字段
        assertNull(MemoryPackage.decode("{\"format\":\"pjm.memory\",\"version\":99,\"entries\":[]}"))
    }

    @Test
    fun knowledgePackageRoundTripsTextAndFlags() {
        val text =
            KnowledgePackage.encode(
                listOf(
                    KnowledgePackage.Doc(title = "资料一", text = "正文一", source = "url", enabled = false),
                ),
            )
        val decoded = KnowledgePackage.decode(text)
        assertNotNull(decoded)
        assertEquals(1, decoded!!.size)
        assertEquals("资料一", decoded.single().title)
        assertEquals("正文一", decoded.single().text)
        assertEquals("url", decoded.single().source)
        assertTrue("停用的资料导入后必须仍然停用", !decoded.single().enabled)

        assertNull(KnowledgePackage.decode("{\"docs\":[]}"))
        assertNull(KnowledgePackage.decode(MemoryPackage.encode(MemoryBook())))
    }

    @Test
    fun overflowMovesIntoTheArchiveInsteadOfDisappearing() =
        runBlocking {
            val store = MemoryStore(context)
            // 一次性 merge 600 条：热记忆上限 500，多出来的 100 条必须进冷库
            val entries = (0 until 600).map { index -> entry("e" + index, "记忆" + index, importance = 3, createdAt = index.toLong()) }
            store.merge(MemoryBook(entries = entries))

            assertEquals(MemoryStore.MAX_ENTRIES, store.load().entries.size)
            assertEquals(600 - MemoryStore.MAX_ENTRIES, MemoryArchive.count(context))

            // 冷库里留的是被挤出去的那批（按「置顶 → 重要度 → 新到旧」排下来的后 100 条）
            val archived = MemoryArchive.read(context)
            assertEquals(100, archived.size)
            val hotEntries = store.load().entries
            val keptTexts = hotEntries.map { it.text }.toSet()
            assertTrue("冷库里的条目不该同时还在热记忆里", archived.none { it.text in keptTexts })
            // 挤出去的是**最旧的 100 条**：重要度相同时按「新到旧」保留，老的自然先出局
            assertEquals((0 until 100).map { "记忆" + it }.toSet(), archived.map { it.text }.toSet())
        }

    @Test
    fun archiveIgnoresUnreadableLinesAndClearEmptiesIt() =
        runBlocking {
            MemoryArchive.append(context, listOf(entry("a", "甲"), entry("b", "乙")))
            assertEquals(2, MemoryArchive.count(context))

            // 一行坏数据不该让整个冷库读不出来
            MemoryArchive.file(context).appendText("{坏行" + "\n")
            assertEquals(2, MemoryArchive.read(context).size)

            MemoryArchive.clear(context)
            assertEquals("清空后冷库应为 0", 0, MemoryArchive.count(context))
        }

    @Test
    fun restoringPutsArchivedEntriesBackIntoMemory() =
        runBlocking {
            val store = MemoryStore(context)
            MemoryArchive.append(context, listOf(entry("a", "甲"), entry("b", "乙")))

            val restored =
                MemoryArchive.restore(context) { entries ->
                    store.merge(MemoryBook(entries = entries), archiveOverflow = false)
                }

            assertEquals(2, restored)
            val hot = store.load().entries
            val texts = hot.map { it.text }.toSet()
            assertTrue("甲" in texts)
            assertTrue("乙" in texts)
            assertEquals("成功恢复后旧冷库应被替换", 0, MemoryArchive.count(context))
        }

    /** merge 失败时冷库一行都不能少，更不能报「已恢复」 */
    @Test
    fun failedRestoreLeavesArchiveIntact() =
        runBlocking {
            MemoryArchive.append(context, listOf(entry("a", "甲")))

            try {
                MemoryArchive.restore(context) { throw IllegalStateException("模拟合并失败") }
                fail("merge 抛异常时 restore 必须原样抛出，不能吞掉")
            } catch (expected: IllegalStateException) {
                assertEquals("模拟合并失败", expected.message)
            }

            assertEquals("失败后冷库条数不变", 1, MemoryArchive.count(context))
            assertEquals("失败后冷库内容不变", "甲", MemoryArchive.read(context).single().text)
        }

    /** merge 放不下的条目要留在冷库，不能被 replace 覆盖掉 */
    @Test
    fun restoreKeepsEntriesThatDidNotFitIntoHotMemory() =
        runBlocking {
            MemoryArchive.append(context, listOf(entry("a", "甲"), entry("b", "乙")))

            val restored =
                MemoryArchive.restore(context) { entries ->
                    // 模拟热记忆只收下第一条，第二条仍然放不下
                    entries.drop(1)
                }

            assertEquals(2, restored)
            val left = MemoryArchive.read(context)
            assertEquals(1, left.size)
            assertEquals("乙", left.single().text)
        }
}
