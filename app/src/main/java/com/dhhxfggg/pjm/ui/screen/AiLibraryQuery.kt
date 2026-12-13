package com.dhhxfggg.pjm.ui.screen

import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeDoc
import com.dhhxfggg.pjm.domain.ai.memory.MemoryEntry
import java.util.Locale

/*
 * 记忆 / 知识库列表的查询与排序。
 *
 * ### 为什么抽成纯函数
 * 条目上限是 500 条记忆、几百份资料，列表必须先筛选再组合。
 * 把这些规则写在 Composable 里时，只能靠点界面验证；抽出来之后，
 * 搜索、筛选、排序的边界（空查询、大小写、置顶优先）都能用单测钉住。
 *
 * ### 搜索只做包含匹配
 * 记忆每条最多 160 字、资料标题通常很短，没必要上分词或模糊匹配。
 * 但必须忽略大小写，并且把空白查询当成「不过滤」——
 * 否则输入框里一个空格会让用户以为数据丢了。
 */

/** 记忆列表的筛选档 */
internal enum class MemoryFilter {
    All,
    Pinned,
    Used,
}

/** 记忆列表的排序档 */
internal enum class MemorySort {
    Recent,
    Importance,
    Usage,
}

/**
 * 过滤 + 排序记忆。
 *
 * 置顶永远排在前面：它是用户明确说「这条更重要」的唯一信号，
 * 任何排序都不应该把它压到后面。
 */
internal fun queryMemories(
    entries: List<MemoryEntry>,
    query: String,
    filter: MemoryFilter,
    sort: MemorySort,
): List<MemoryEntry> {
    val needle = query.trim()
    return entries
        .asSequence()
        .filter { needle.isEmpty() || it.text.contains(needle, ignoreCase = true) }
        .filter {
            when (filter) {
                MemoryFilter.All -> true
                MemoryFilter.Pinned -> it.pinned
                MemoryFilter.Used -> it.useCount > 0
            }
        }.sortedWith(memoryComparator(sort))
        .toList()
}

private fun memoryComparator(sort: MemorySort): Comparator<MemoryEntry> {
    val primary =
        when (sort) {
            MemorySort.Recent -> compareByDescending<MemoryEntry> { it.createdAt }
            MemorySort.Importance -> compareByDescending<MemoryEntry> { it.importance }
            MemorySort.Usage -> compareByDescending<MemoryEntry> { it.useCount }
        }
    return compareByDescending<MemoryEntry> { it.pinned }
        .then(primary)
        .thenByDescending { it.createdAt }
}

/** 知识库列表的筛选档 */
internal enum class KnowledgeFilter {
    All,
    Enabled,
    Disabled,
    Truncated,
}

/** 知识库列表的排序档 */
internal enum class KnowledgeSort {
    Recent,
    Title,
    Size,
}

/**
 * 过滤 + 排序知识库资料。
 *
 * 停用与截断是两种独立状态：前者是用户主动关掉检索，后者是导入时内容不全。
 * 筛选项分开，用户才能分别处理「我先关掉的」和「本来就不完整的」。
 */
internal fun queryKnowledge(
    docs: List<KnowledgeDoc>,
    query: String,
    filter: KnowledgeFilter,
    sort: KnowledgeSort,
    fullTextMatches: Set<String> = emptySet(),
): List<KnowledgeDoc> {
    val needle = query.trim()
    return docs
        .asSequence()
        .filter {
            needle.isEmpty() ||
                it.title.contains(needle, ignoreCase = true) ||
                it.id in fullTextMatches
        }.filter {
            when (filter) {
                KnowledgeFilter.All -> true
                KnowledgeFilter.Enabled -> it.enabled
                KnowledgeFilter.Disabled -> !it.enabled
                KnowledgeFilter.Truncated -> it.truncated
            }
        }.sortedWith(knowledgeComparator(sort))
        .toList()
}

private fun knowledgeComparator(sort: KnowledgeSort): Comparator<KnowledgeDoc> {
    val primary =
        when (sort) {
            KnowledgeSort.Recent -> compareByDescending<KnowledgeDoc> { it.createdAt }
            KnowledgeSort.Title -> compareBy<KnowledgeDoc> { it.title.lowercase(Locale.ROOT) }
            KnowledgeSort.Size -> compareByDescending<KnowledgeDoc> { it.charCount }
        }
    return primary.thenByDescending { it.createdAt }
}
