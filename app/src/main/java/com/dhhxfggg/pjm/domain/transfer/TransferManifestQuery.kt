package com.dhhxfggg.pjm.domain.transfer

/** 服务端清单里的轻量条目：只保留拉取/下发必需字段，不常驻 contentHash/perceptualHash 等大字符串。 */
data class CabinetManifestItem(
    val relativePath: String,
    val name: String,
    val displayName: String,
    val size: Long,
    val category: String,
    val lastModified: Long,
    val importedAt: Long,
    val originUuid: String = "",
) {
    val stampMs: Long get() = if (importedAt > 0L) importedAt else lastModified
}

object TransferManifestQuery {
    const val DEFAULT_PAGE_LIMIT = 2000
    const val MAX_PAGE_LIMIT = 2000

    fun parseCategories(query: Map<String, String>): Set<String> {
        val multi = query["categories"].orEmpty()
        if (multi.isNotBlank()) {
            return multi
                .split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toSet()
        }
        val single = query["category"].orEmpty().trim()
        return if (single.isEmpty()) emptySet() else setOf(single)
    }

    fun parseLimit(query: Map<String, String>): Int = query["limit"]?.toIntOrNull()?.takeIf { it > 0 }?.coerceAtMost(MAX_PAGE_LIMIT) ?: DEFAULT_PAGE_LIMIT

    fun parseOffset(query: Map<String, String>): Int = (query["offset"]?.toIntOrNull() ?: 0).coerceAtLeast(0)

    fun matches(
        item: CabinetManifestItem,
        categories: Set<String>,
        fromMs: Long,
        toMs: Long,
    ): Boolean {
        if (categories.isNotEmpty() && item.category !in categories) return false
        val stamp = item.stampMs
        return (fromMs <= 0L || stamp >= fromMs) && (toMs <= 0L || stamp <= toMs)
    }

    /** 单次遍历直接流式输出匹配区间 [offset, offset+limit)，不分配全量 filtered 列表。 */
    fun writePageJson(
        items: List<CabinetManifestItem>,
        query: Map<String, String>,
        escape: (String) -> String,
        metaJson: (CabinetManifestItem) -> String,
    ): String {
        val cats = parseCategories(query)
        val fromMs = query["from"]?.toLongOrNull() ?: 0L
        val toMs = query["to"]?.toLongOrNull() ?: 0L
        val limit = parseLimit(query)
        val offset = parseOffset(query)
        val sb = StringBuilder(limit * 160 + 2)
        sb.append('[')
        var seen = 0
        var emitted = 0
        for (e in items) {
            if (!matches(e, cats, fromMs, toMs)) continue
            if (seen < offset) {
                seen++
                continue
            }
            if (emitted >= limit) break
            if (emitted > 0) sb.append(',')
            emitted++
            sb
                .append("{\"p\":\"")
                .append(escape(e.relativePath))
                .append("\",\"n\":\"")
                .append(escape(e.displayName))
                .append("\",\"s\":")
                .append(e.size)
            sb.append(metaJson(e))
        }
        sb.append(']')
        return sb.toString()
    }
}
