package com.dhhxfggg.pjm.domain.transfer

/** 取回前确认弹窗展示的规模摘要（由已选文件夹聚合而来） */
data class PullConfirmationSummary(
    val folderCount: Int,
    val fileCount: Int,
    val totalBytes: Long,
    val categories: List<String>,
)

/**
 * 取回前确认的纯逻辑：只有确实选中了仍存在的文件夹才需要确认，并聚合数量/文件数/体积/分类。
 *
 * 选中集合可能包含轮询后已消失的文件夹 key，按 folders 实际成员过滤；
 * 一个都不剩时返回 null（不弹空确认）。
 */
object PullConfirmationPolicy {
    fun summarize(
        folders: List<PcFolder>,
        selectedKeys: Set<String>,
    ): PullConfirmationSummary? {
        val chosen = folders.filter { it.key in selectedKeys }
        if (chosen.isEmpty()) return null
        return PullConfirmationSummary(
            folderCount = chosen.size,
            fileCount = chosen.sumOf { it.count },
            totalBytes = chosen.sumOf { it.size },
            categories = chosen.map { it.category }.distinct(),
        )
    }
}
