package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.reader.Paginator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `Paginator.paginate` 的真实分页行为（#262）。
 *
 * `ReaderPageHeightTest` 只验证了两个纯函数之间的关系，
 * 完全没测 `ReaderScreen` 里真正用的分页实现。204 号那个「段落比一页高就被截断」的 bug
 * 本该被这个文件覆盖。
 *
 * 分页语义（与点击后 SQL 的区间语义一致）：
 *  - 每页起始下标严格递增；
 *  - 连续两页的段落不重叠、不遗漏；
 *  - 超高一页的段落独占一页，且它后面的段落必须另起一页（否则被裁掉且翻不到）。
 */
class F8PaginatorTest {
    @Test
    fun longParagraphIsNotTruncated() {
        // 一段比整页高 5 倍：它必须独占一页，且不能把后面的内容挤出页面序列
        val heights = floatArrayOf(20f, 20f, 500f, 20f, 20f)
        val starts = Paginator.paginate(heights, 100f)
        assertTrue("超长段必须独占一页", starts.contains(2))
        assertTrue("超长段后的段落必须另起一页（否则被裁掉且翻不到）", starts.contains(3))
        assertEquals("起点必须严格递增", starts.sorted(), starts)
        assertEquals("起点不得重复", starts.size, starts.distinct().size)
    }

    @Test
    fun everyParagraphBelongsToExactlyOnePage() {
        val heights = floatArrayOf(30f, 40f, 90f, 10f, 200f, 15f, 15f, 60f)
        val starts = Paginator.paginate(heights, 100f)
        val covered = BooleanArray(heights.size)
        starts.forEachIndexed { index, start ->
            val end = if (index + 1 < starts.size) starts[index + 1] else heights.size
            for (i in start until end) {
                assertTrue("段落 " + i + " 被两个页覆盖", !covered[i])
                covered[i] = true
            }
        }
        assertTrue("每段都必须落在某一页里", covered.all { it })
    }

    @Test
    fun firstPageAlwaysStartsAtZero() {
        val starts = Paginator.paginate(floatArrayOf(500f, 20f), 100f)
        assertEquals(0, starts.first())
    }

    @Test
    fun consecutiveOversizedParagraphsEachGetTheirOwnPage() {
        // 连续两段都超过整页：必须各自独占一页
        val starts = Paginator.paginate(floatArrayOf(20f, 500f, 600f, 20f), 100f)
        assertTrue("超高段 1 必须独占一页", starts.contains(1))
        assertTrue("超高段 2 必须独占一页", starts.contains(2))
        assertTrue("超高段后的段落必须另起页", starts.contains(3))
    }

    @Test
    fun pageCountMatchesNumberOfStarts() {
        val heights = FloatArray(20) { 25f }
        val starts = Paginator.paginate(heights, 100f)
        assertEquals(Paginator.pageCount(starts), starts.size)
    }

    @Test
    fun pageOfMapsEveryParagraphToItsPage() {
        val heights = FloatArray(20) { 25f }
        val starts = Paginator.paginate(heights, 100f)
        // 每个段落映射出的页号必须落在有效范围内，且随下标单调不减
        var last = 0
        for (i in heights.indices) {
            val page = Paginator.pageOf(starts, i)
            assertTrue("页号越界: " + page, page in starts.indices)
            assertTrue("页号必须随下标单调不减", page >= last)
            last = page
        }
    }

    @Test
    fun emptyInputYieldsSingleEmptyPage() {
        assertEquals(listOf(0), Paginator.paginate(FloatArray(0), 100f))
        assertEquals(1, Paginator.pageCount(Paginator.paginate(FloatArray(0), 100f)))
    }

    @Test
    fun zeroHeightParagraphsDoNotCreateInfinitePages() {
        // 高度为 0 的空段：不能把页面数撑成段落数（每页至少要有一页）
        val starts = Paginator.paginate(floatArrayOf(0f, 0f, 0f, 0f), 100f)
        assertEquals("空段不该产生额外页", listOf(0), starts)
    }
}
