package com.dhhxfggg.pjm.domain.util

import com.dhhxfggg.pjm.data.model.FileEntity

/**
 * 一次完整性检查的结果。
 *
 * ### 为什么不是 Map<String, List<FileEntity>>
 * 孤儿文件来自磁盘遍历，数量没有上限；旧实现给每个孤儿都构造一个
 * [FileEntity]，十万级目录会在检查时把内存顶上去。界面其实只需要条数，
 * 因此 [orphans] 只保留有限样本，[orphanCount] 才是准确总数。
 *
 * 其余三个桶来自数据库分页，数量受库大小约束，保留实体是为了让测试和
 * 将来的「点开看具体文件」仍能拿到路径。
 */
data class IntegrityReport(
    val missing: List<FileEntity>,
    val corrupted: List<FileEntity>,
    val unchecked: List<FileEntity>,
    /** 最多 [MAX_ORPHAN_SAMPLES] 条，只用于展示/测试；判断数量用 [orphanCount] */
    val orphans: List<FileEntity>,
    /** 磁盘上真实孤儿总数；可能大于 [orphans].size */
    val orphanCount: Int = orphans.size,
) {
    val hasProblems: Boolean
        get() = missing.isNotEmpty() || corrupted.isNotEmpty() || unchecked.isNotEmpty() || orphanCount > 0

    companion object {
        /** 孤儿样本上限：只影响内存，不影响计数 */
        const val MAX_ORPHAN_SAMPLES = 2_000
    }
}
