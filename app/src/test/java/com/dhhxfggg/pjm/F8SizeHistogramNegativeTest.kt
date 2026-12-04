package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.ui.viewmodel.buildSizeHistogram
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 直方图对**负数 size** 的处理（#258）。
 *
 * 库里若有负数 size（脏数据），旧实现用 `sorted.drop(zeroCount)` 按**下标**丢掉前 zeroCount 个：
 * 负数比 0 更小、排在更前面，于是 drop 丢掉的是负数、把 0 留在 nonzero 里，
 * min 变成 0 → `ln(0)` = -Infinity → 所有档边界塌缩，整张直方图退化成「全部文件一档」。
 * 各档计数之和也不再等于 total。
 *
 * 现在用 `filter { it > 0 }`：负数被排除在分档之外，0 字节单独成档。
 */
class F8SizeHistogramNegativeTest {
    @Test
    fun negativeSizesDoNotCollapseTheHistogram() {
        // 负数 + 0 字节 + 跨越多个数量级的正常文件
        val input =
            listOf(
                -100L,
                -1L,
                0L,
                1024L,
                1L shl 20,
                1L shl 24,
            )
        val histogram = buildSizeHistogram(input)
        val nonzeroBuckets = histogram.buckets.count { it.start >= 1L }
        assertTrue(
            "负数脏数据不得让分档塌缩成一档（实际 " + nonzeroBuckets + " 档）",
            nonzeroBuckets >= 2,
        )
    }

    @Test
    fun bucketCountsNeverExceedTotalWhenNegativeSizesExist() {
        val input = listOf(-5L, -3L, 0L, 100L, 10_000L, 1_000_000L)
        val histogram = buildSizeHistogram(input)
        val sum = histogram.buckets.sumOf { it.count }
        assertTrue(
            "各档计数之和不得超过输入条数（负数不是任何一档能查到的）",
            sum <= input.size,
        )
        // total 仍是输入条数：界面上「共 N 个文件」必须是真实条数
        assertEquals(input.size, histogram.total)
    }

    @Test
    fun allNegativeSizesYieldNoBuckets() {
        val histogram = buildSizeHistogram(listOf(-1L, -2L, -100L))
        assertEquals(3, histogram.total)
        assertTrue(
            "全是负数时没有任何一档能覆盖它们，不能凭空造档",
            histogram.buckets.isEmpty(),
        )
    }

    @Test
    fun zeroBucketStillIsolatedWhenNegativesArePresent() {
        val input = listOf(-9L, 0L, 5_000L, 500_000L)
        val histogram = buildSizeHistogram(input)
        val zeroBucket = histogram.buckets.firstOrNull()
        assertTrue("必须存在 0 字节档", zeroBucket != null)
        assertEquals(0L, zeroBucket!!.start)
        assertEquals(1L, zeroBucket.end)
        assertEquals("0 字节档只能装 0 字节文件", 1, zeroBucket.count)
    }

    @Test
    fun negativeSizeIsNeverCountedIntoAnyBucket() {
        val input = listOf(-100L, 0L, 1024L)
        val histogram = buildSizeHistogram(input)
        histogram.buckets.forEach { bucket ->
            assertTrue(
                "负数不可能落在 [" + bucket.start + ", " + bucket.end + ") 里",
                bucket.start >= 0L,
            )
        }
    }
}
