package com.dhhxfggg.pjm.ui.viewmodel

import kotlin.math.exp
import kotlin.math.ln

/**
 * 单个档位：左闭右开到 [end]，[isLast] 为 true 时表示"最后一档"（文案用"X 以上"）。
 */
data class SizeBucket(
    val start: Long,
    val end: Long,
    val count: Int,
    val isLast: Boolean,
)

/**
 * 某个分类下所有文件的「大小分布」统计结果。
 *
 * [total] 是真实参与统计的文件条数（即传入列表的 size），不是抽样后的样本数；
 * 各档 [SizeBucket.count] 之和恒等于 [total]，界面上的「共 N 个文件」直接用 [total]。
 */
data class SizeHistogram(
    val total: Int,
    val buckets: List<SizeBucket>,
) {
    /** 各档中的最大计数（空直方图为 0），供进度条求比例用 */
    val maxCount: Int
        get() = buckets.maxOfOrNull { it.count } ?: 0

    companion object {
        val EMPTY = SizeHistogram(total = 0, buckets = emptyList())
    }
}

/**
 * 按数据本身切档，而不是写死「<0.5 MB / 0.5–1 MB / …」那一套。
 *
 * 固定档位有两个毛病：
 *  1. 没有代表性 —— 图片几乎全在 1 MB 以下，固定十档时前两档就吃掉 95%，
 *     后八档永远接近 0，看不出真正集中的区间；
 *  2. 浪费显示空间 —— 中间夹着若干计数为 0 的档，白白占掉好几行。
 *
 * 改为取真实的最小、最大字节数，在两者之间按几何级数（对数刻度）等分，
 * 再把计数为 0 的档并入邻居：每行都有数据，档宽也随数量级自适应。
 *
 * 纯函数：输入全量 size 列表，输出直方图，不抽样、不丢数据；
 * 调用方（ViewModel）算完即丢弃原始列表，UI State 里只留 [SizeHistogram]。
 */
fun buildSizeHistogram(
    sizes: List<Long>,
    targetBuckets: Int = 6,
): SizeHistogram {
    if (sizes.isEmpty()) return SizeHistogram.EMPTY
    val total = sizes.size
    val sorted = sizes.sorted()

    // 0 字节文件必须单独成档：
    //  - 用 coerceAtLeast(1) 把最小刻度抬到 1 会让 0 字节文件被塞进第一档，
    //    而该档下发的查询是 size >= 1 —— 计数里有它、点进去却查不到；
    //  - 直接取 min = 0 更糟：ln(0) = -Infinity 会让所有档边界塌缩成一个，
    //    整张直方图退化成「全部文件一档」。
    // [0,1) 与查询条件 size >= 0 AND size < 1 精确对应，其余文件再按对数刻度分档。
    // 只把「恰好 0 字节」算进 [0,1) 档：负数是数据库脏数据，
    // 若并进来，点击该档下发的 size >= 0 同样查不到它，又是一处「计数与内容对不上」。
    // 负数单独丢弃不影响 total（total 取的是输入条数），也不会让分档失真。
    val zeroCount = sorted.count { it == 0L }
    // 必须用 filter 而不是 drop(zeroCount)：
    // drop 按**下标**丢掉前 zeroCount 个，而负数比 0 更小、排在更前面。
    // 库里真有负数 size 时，drop 丢掉的是负数、把 0 留在 nonzero 里，
    // min 变成 0 → ln(0) = -Infinity → 整张直方图塌成一档。
    // filter { it > 0 } 同时把负数脏数据排除在外（负数不是任何一档的下界条件能查到的）。
    val nonzero = sorted.filter { it > 0L }
    val zeroBucket =
        if (zeroCount > 0) SizeBucket(start = 0L, end = 1L, count = zeroCount, isLast = false) else null

    if (nonzero.isEmpty()) {
        // 全是 0 字节文件：只有一个真实档。
        // 全是负数（脏数据）时一个档都没有 —— 这里必须允许 zeroBucket 为空并直接返回，
        // 不能对它强制非空（库里出现负数 size 就会抛 NPE，整张热力图崩掉）。
        // total 仍是输入条数：界面上「共 N 个文件」必须是真实条数，不能因为脏数据就少报。
        if (zeroBucket == null) return SizeHistogram(total, emptyList())
        return SizeHistogram(total, listOf(zeroBucket.copy(isLast = true)))
    }

    fun finish(buckets: List<SizeBucket>): SizeHistogram {
        val marked = buckets.mapIndexed { i, b -> b.copy(isLast = i == buckets.lastIndex) }
        return SizeHistogram(total, marked)
    }

    val min = nonzero.first()
    val max = nonzero.last()
    if (min == max) {
        val single = SizeBucket(min, max, nonzero.size, isLast = true)
        return finish(listOfNotNull(zeroBucket, single))
    }

    // 不同取值太少时不必强行切满，避免出现「同一档里只有一个值」的空档感
    val distinct = nonzero.distinct().size
    val bucketCount = targetBuckets.coerceAtMost(distinct).coerceAtLeast(2)

    val logMin = ln(min.toDouble())
    val logMax = ln(max.toDouble())
    val step = (logMax - logMin) / bucketCount
    val edges = LongArray(bucketCount + 1)
    for (i in 0..bucketCount) {
        edges[i] =
            if (i == bucketCount) {
                max
            } else {
                exp(logMin + step * i).toLong().coerceAtLeast(min)
            }
    }
    edges[0] = min
    // 几何分档可能因为取整产生相邻相同的边界：去掉重复，避免出现 0.9–0.9 这种档
    val unique = edges.distinct().sorted().toLongArray()
    if (unique.size < 2) {
        return finish(listOfNotNull(zeroBucket, SizeBucket(min, max, nonzero.size, isLast = true)))
    }

    val counts = IntArray(unique.size - 1)
    nonzero.forEach { size ->
        // 分档语义是 [unique[i], unique[i+1])，与点击后 SQL 的 size >= start AND size < end 一致。
        // binarySearch 命中时返回的就是 i（该值恰为下界，属于第 i 档），必须直接用 i；
        // 若统一再减 1，落在档边界上的文件会记进下一档，而点进去又查不到它。
        val hit = unique.binarySearch(size)
        val index = if (hit >= 0) hit.coerceAtMost(counts.lastIndex) else (-hit - 2).coerceIn(0, counts.lastIndex)
        counts[index]++
    }

    // 合并空档：把 0 计数的档并进前一个有数据的档，保证每一行都代表真实数据
    val merged = mutableListOf<SizeBucket>()
    for (i in counts.indices) {
        val start = unique[i]
        val end = unique[i + 1]
        if (counts[i] == 0) {
            if (merged.isNotEmpty()) {
                val last = merged.removeAt(merged.lastIndex)
                merged.add(last.copy(end = end))
            }
            continue
        }
        merged.add(SizeBucket(start, end, counts[i], isLast = false))
    }
    return finish(listOfNotNull(zeroBucket, *merged.toTypedArray()))
}
