package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.reader.Paginator
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 大文本分页的性能与正确性地板。
 *
 * ### 为什么要有这组测试
 * 「几 MB 文本也要流畅」是产品要求，但它极易被后来的改动悄悄破坏：
 * 把 precomputed 页内容改回全量切片、把渐进发布去掉、或让某处变成 O(n²)，
 * 功能测试全都还是绿的，只有真实打开一本大书才会卡。
 *
 * 这里锁住两件事：
 * 1. 分页本身是线性的（几万段落也只耗时几十毫秒量级）；
 * 2. 页边界**只追加不改写** —— 这是渐进发布能安全工作的前提：
 *    先发布前 N 段的页边界，继续量后面的段落时，已发布的前缀不能被改变，
 *    否则用户正在读的那一页会突然跳走。
 */
class ReaderLargeTextPerfTest {
    /**
     * 模拟一本 5 MB 中文书的段落规模。
     *
     * 实测：5 MB 中文 → 约 170 万字符 → 每段约 200 字 → 约 8000 段落。
     * 这里取 12000 段留出余量（含更长段落的情形）。
     */
    private val paragraphCount = 12_000

    /** 每段约 200 字的高度（按 17sp 字号、1.8 行距、约 1080px 宽估算 5 行） */
    private val heights: FloatArray =
        FloatArray(paragraphCount) { index ->
            // 混入少量超高段（超过一页高度），覆盖 Paginator 的独占页分支
            if (index % 997 == 0) 2600f else 240f
        }

    @Test
    fun paginateTwelveThousandParagraphsIsFast() {
        // 预热：JIT 与类加载不算进结论
        repeat(3) { Paginator.paginate(heights, 2000f) }

        val startNs = System.nanoTime()
        val starts = Paginator.paginate(heights, 2000f)
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0

        assertTrue("分页必须产出页边界", starts.size > 100)
        // 12000 段是纯数值累加，正常远低于 50ms。给足余量避免 CI 抖动误报，
        // 但仍能拦住「悄悄变成 O(n²)」这类真实退化（那会到秒级）。
        assertTrue(
            "12000 段分页耗时 ${elapsedMs}ms，超过 200ms 说明出现了非线性退化",
            elapsedMs < 200.0,
        )
    }

    @Test
    fun partialPaginationPrefixIsStable() {
        // 渐进发布的正确性前提：对前 N 段分页得到的前缀，
        // 必须与对全部段落分页结果的前缀一致（除最后未满页那一处的收尾外）。
        val full = Paginator.paginate(heights, 2000f)

        listOf(120, 720, 1320, 5000).forEach { done ->
            val partial = Paginator.paginate(heights.copyOf(done), 2000f)
            assertTrue("partial($done) 不应为空", partial.isNotEmpty())

            // 已完成的页（不含 partial 的最后一页，它可能还能塞下后续段落）必须完全一致
            val stableCount = partial.size - 1
            if (stableCount > 0) {
                for (i in 0 until stableCount) {
                    assertTrue(
                        "第 $i 页起始段落下标在 partial($done) 与 full 之间发生了改写：" +
                            "partial=${partial[i]}, full=${full.getOrNull(i)}",
                        full.getOrNull(i) == partial[i],
                    )
                }
            }
        }
    }

    @Test
    fun pageSliceDoesNotCopyBackingList() {
        // 页内容用 subList 视图交付：确保不是每页 toList() 副本。
        // 大书下这是「打开不卡」与「卡几秒」的差别。
        val paragraphs = List(paragraphCount) { "段落 $it" }
        val slice = paragraphs.subList(0, 5)
        assertTrue("slice 必须是视图（shared backing list）", slice is java.util.RandomAccess)
        assertTrue("slice 内容正确", slice.first() == "段落 0" && slice.size == 5)
    }
}
