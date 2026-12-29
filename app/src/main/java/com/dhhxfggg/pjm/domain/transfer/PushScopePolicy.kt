package com.dhhxfggg.pjm.domain.transfer

/**
 * 「发到电脑」的范围选择纯逻辑：分类多选 + 显式「全部日期 / 按日期选」。
 * 修复旧交互最坑的一点：旧代码用 `selectedDates.isEmpty()` 同时表示「未筛选=传全部」和「还没选」，
 * 用户把勾掉的日期清空想「只传剩下的/重选」时反而会把全库传出去。
 */
data class PushSelectionSummary(
    val categoryCount: Int,
    val dateCount: Int,
    val isAllDates: Boolean,
    val fileCount: Int,
    val totalBytes: Long,
    val canStart: Boolean,
)

object PushScopePolicy {
    enum class DateMode { ALL, SELECTED }

    val ALL_CATEGORIES: List<String> = listOf("images", "videos", "bili_videos", "audios", "texts", "pjm", "others")

    fun canStart(
        mode: DateMode,
        selectedCategories: Set<String>,
        selectedDates: Set<String>,
        busy: Boolean = false,
    ): Boolean {
        if (busy) return false
        if (selectedCategories.none { it in ALL_CATEGORIES }) return false
        return when (mode) {
            DateMode.ALL -> true
            DateMode.SELECTED -> selectedDates.isNotEmpty()
        }
    }

    /** 返回空列表表示「全部日期」；仅在 SELECTED 模式下返回非空日期列表。 */
    fun effectiveDates(
        mode: DateMode,
        selectedDates: Set<String>,
    ): List<String> = if (mode == DateMode.ALL) emptyList() else selectedDates.sorted()

    fun normalizeCategories(
        selected: Set<String>,
        fallbackAll: Boolean = false,
    ): List<String> {
        val clean = selected.filter { it in ALL_CATEGORIES }
        if (clean.isEmpty() && fallbackAll) return ALL_CATEGORIES
        return ALL_CATEGORIES.filter { it in clean }
    }

    fun toggleCategory(
        current: Set<String>,
        category: String,
        maxSelect: Int = ALL_CATEGORIES.size,
    ): Set<String> {
        if (category !in ALL_CATEGORIES) return current
        if (category in current) return current - category
        if (current.size >= maxSelect) return current
        return current + category
    }

    fun toggleGroup(
        current: Set<String>,
        group: Collection<String>,
    ): Set<String> {
        if (group.isEmpty()) return current
        val g = group.toSet()
        return if (g.all { it in current }) current - g else current + g
    }

    fun daysInMonth(
        allDays: List<String>,
        monthPrefix: String,
    ): List<String> = allDays.filter { it.startsWith(monthPrefix) }

    fun recentDays(
        sortedNewestFirst: List<String>,
        n: Int,
    ): List<String> = sortedNewestFirst.take(n.coerceAtLeast(0))

    /** 从 yyyy-MM-dd 列表收集全部月份（yyyy-MM），新的在前。 */
    fun monthsOf(allDays: List<String>): List<String> =
        allDays
            .map { it.take(7) }
            .filter { it.length == 7 }
            .distinct()
            .sortedDescending()

    /** yyyy-MM-dd 本地日期 → importedDay（自 1970-01-01 起本地天数），供 SQL 走 importedDay 索引精确查询 */
    fun epochDayOfLocalDate(date: String): Int {
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
        fmt.isLenient = false
        val millis = fmt.parse(date)?.time ?: return 0
        val offset =
            java.util.TimeZone
                .getDefault()
                .getOffset(millis)
        return Math.floorDiv(millis + offset, 86_400_000L).toInt()
    }

    fun startOfLocalDateMs(date: String): Long {
        val day = epochDayOfLocalDate(date)
        val utc = day.toLong() * 86_400_000L
        return utc -
            java.util.TimeZone
                .getDefault()
                .getOffset(utc)
    }

    fun endOfLocalDateMs(date: String): Long = startOfLocalDateMs(date) + 86_399_999L

    /** 本地聚合摘要：categoryDayStats[cat][day] = count to bytes */
    fun summarize(
        mode: DateMode,
        selectedCategories: Set<String>,
        selectedDates: Set<String>,
        categoryDayStats: Map<String, Map<String, Pair<Int, Long>>>,
        busy: Boolean = false,
    ): PushSelectionSummary {
        val cats = selectedCategories.filter { it in ALL_CATEGORIES }
        var files = 0L
        var bytes = 0L
        var dateCount = 0
        val matchedDays = HashSet<String>()
        for (c in cats) {
            val byDay = categoryDayStats[c].orEmpty()
            if (mode == DateMode.ALL) {
                for ((d, cb) in byDay) {
                    files += cb.first
                    bytes += cb.second
                    matchedDays.add(d)
                }
            } else {
                for (d in selectedDates) {
                    val cb = byDay[d] ?: continue
                    files += cb.first
                    bytes += cb.second
                }
            }
        }
        dateCount = if (mode == DateMode.ALL) matchedDays.size else selectedDates.size
        return PushSelectionSummary(
            categoryCount = cats.size,
            dateCount = dateCount,
            isAllDates = mode == DateMode.ALL,
            fileCount = files.toInt(),
            totalBytes = bytes,
            canStart = canStart(mode, selectedCategories, selectedDates, busy) && files > 0L,
        )
    }
}
