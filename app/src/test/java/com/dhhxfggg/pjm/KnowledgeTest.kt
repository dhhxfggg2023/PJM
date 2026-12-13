package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.ContextManager
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeChunker
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeCodec
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeDoc
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeHit
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgePrompt
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeText
import com.dhhxfggg.pjm.domain.reader.ArticleText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 知识库的核心行为：切块、编解码、注入上限。
 *
 * 检索本身依赖 Context/DataStore，放在设备上验；这里守住"能切、能存、能读、不超预算"。
 */
class KnowledgeTest {
    @Test
    fun shortTextStaysOneChunk() {
        val chunks = KnowledgeChunker.split("一句话的资料")
        assertEquals(1, chunks.size)
        assertEquals("一句话的资料", chunks.single())
    }

    @Test
    fun longTextSplitsIntoBoundedChunks() {
        val text = "这是一段很长的资料，".repeat(200)
        val chunks = KnowledgeChunker.split(text)
        assertTrue(chunks.size >= 3)
        chunks.forEach { chunk ->
            assertTrue("chunk too big: " + chunk.length, chunk.length <= KnowledgeChunker.TARGET_CHARS + KnowledgeChunker.OVERLAP_CHARS + 10)
        }
    }

    @Test
    fun codecRoundTrips() {
        val docs =
            listOf(
                KnowledgeDoc(id = "d1", title = "书一", charCount = 1200, chunkCount = 3, createdAt = 5L),
                KnowledgeDoc(id = "d2", title = "书二", enabled = false),
            )
        val decoded = KnowledgeCodec.decode(KnowledgeCodec.encode(docs))
        assertEquals(2, decoded.size)
        assertEquals("书一", decoded[0].title)
        assertEquals(3, decoded[0].chunkCount)
        assertTrue(!decoded[1].enabled)
    }

    @Test
    fun promptCarriesSourceAndStaysWithinBudget() {
        val hits =
            listOf(
                KnowledgeHit("d1", "PJM 手册", "第一段原文".repeat(60), 0.9),
                KnowledgeHit("d2", "另一本", "第二段原文".repeat(60), 0.8),
            )
        val block = KnowledgePrompt.render(hits, maxTokens = 700)
        assertNotNull(block)
        assertTrue(block!!.contains("PJM 手册"))
        assertTrue(ContextManager.estimateTokens(block) <= 700)
    }

    @Test
    fun clampLeavesShortTextAlone() {
        val (body, truncated) = KnowledgeText.clamp("短资料")
        assertEquals("短资料", body)
        assertTrue(!truncated)
    }

    /**
     * 超长时切在**段落边界**上。
     *
     * 拦腰砍断一句话的代价不只是难看：后半句会变成一块孤立的文字，
     * 检索命中它时模型看到的正是那半句。
     */
    @Test
    fun clampCutsOnParagraphBoundary() {
        val text = "a".repeat(50) + "\n" + "b".repeat(300)
        val (body, truncated) = KnowledgeText.clamp(text, max = 100)
        assertTrue(truncated)
        assertEquals("a".repeat(50), body)
    }

    /** 上限内原样返回，一个字都不能动 */
    @Test
    fun clampKeepsTextUnderLimitUntouched() {
        val text = "第一段\n\n第二段"
        val (body, truncated) = KnowledgeText.clamp(text, max = 10_000)
        assertEquals(text, body)
        assertTrue(!truncated)
    }

    /**
     * 正文抽取：脚本、样式、导航、页脚一律丢掉，只留文章。
     *
     * 不丢的话，用户问「这篇文章讲了什么」时命中的会是页脚版权声明 ——
     * 词面检索不分主次，页脚和正文一样算分。
     */
    @Test
    fun articleTextDropsScriptsAndPageShell() {
        val html =
            """
            <html><head><title>标题</title><style>.a{}</style></head>
            <body><nav>导航</nav><article><p>正文第一段</p><p>正文第二段</p></article>
            <footer>页脚</footer><script>var a=1</script></body></html>
            """.trimIndent()
        val extracted = ArticleText.extract(html)
        assertEquals("标题", extracted.title)
        assertTrue(extracted.text.contains("正文第一段"))
        assertTrue(extracted.text.contains("正文第二段"))
        assertTrue(!extracted.text.contains("页脚"))
        assertTrue(!extracted.text.contains("导航"))
        assertTrue(!extracted.text.contains("var a"))
    }

    /**
     * 没有 `<article>` 的页面（大多数）只能靠「丢掉导航/页脚」这一条。
     *
     * 单独钉一次：上面那条测试里正文块占了全页一半以上，即使不丢导航，
     * 「只取 article」也会把导航排除掉 —— 那条测试挂不住这条回归。
     */
    @Test
    fun articleTextWithoutArticleTagStillDropsChrome() {
        val html =
            """
            <html><head><title>无文章标签的页面</title></head>
            <body><nav>导航 菜单</nav><div><p>正文第一段</p><p>正文第二段</p></div>
            <footer>页脚 版权</footer></body></html>
            """.trimIndent()
        val extracted = ArticleText.extract(html)
        assertTrue(extracted.text.contains("正文第一段"))
        assertTrue(!extracted.text.contains("导航"))
        assertTrue(!extracted.text.contains("页脚"))
    }

    @Test
    fun codecKeepsTruncatedFlag() {
        val doc = KnowledgeDoc(id = "d1", title = "长书", truncated = true)
        assertTrue(KnowledgeCodec.decode(KnowledgeCodec.encode(listOf(doc))).single().truncated)
    }
}
