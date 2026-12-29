package com.dhhxfggg.pjm.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dhhxfggg.pjm.data.repository.FileRepository
import com.dhhxfggg.pjm.domain.util.CabinetManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Calendar
import java.util.Locale
import javax.inject.Inject

/**
 * 热力图的一格：某一天及其入库数量。
 *
 * @param epochDay 自 1970-01-01 起的天数
 * @param count 当天入库的文件数
 */
data class HeatmapDay(
    val epochDay: Long,
    val count: Int,
)

data class HeatmapUiState(
    val counts: Map<Long, Int> = emptyMap(),
    /**
     * 最近 53 周网格的第一天（周一），作为整张网格的起点。
     */
    val startDay: Long = 0L,
    val today: Long = 0L,
    val total: Long = 0L,
    val last30: Int = 0,
    val currentStreak: Int = 0,
    val longestStreak: Int = 0,
    /**
     * 各分类的「单个文件大小分布」直方图（热力图下方用）。
     *
     * 只保留统计结果（total 与每档 count），不持有原始 size 列表：
     * 四万条 size 挂在 State 上会白白占内存，而界面只需要形状与真实总数。
     */
    val sizeHistograms: Map<String, SizeHistogram> = emptyMap(),
    val isLoading: Boolean = true,
)

/**
 * 首页「资源柜占用」长按进入的入库热力图。
 *
 * 数据来自 files.importedDay（写入时预计算的本地时区入库日），
 * 聚合与最近日期查询都能沿索引完成，不再对每行求日期表达式。
 */
@HiltViewModel
class CabinetHeatmapViewModel
    @Inject
    constructor(
        private val repository: FileRepository,
    ) : ViewModel() {
        private val _state = MutableStateFlow(HeatmapUiState())
        val state: StateFlow<HeatmapUiState> = _state.asStateFlow()

        /**
         * 大小分布里选中的「分类 + 档位」。放在 ViewModel 而不是 Composable 的 remember 里：
         * 点某一档会导航到文件库，热力页的 Composable 随之销毁；返回时返回栈条目未变、ViewModel 仍在，
         * 选中的分类与档位因此得以保留。
         */
        private val _sizeSelection = MutableStateFlow<Pair<String, Int>?>(null)
        val sizeSelection: StateFlow<Pair<String, Int>?> = _sizeSelection.asStateFlow()

        fun setSizeSelection(selection: Pair<String, Int>?) {
            _sizeSelection.value = selection
        }

        init {
            load()
        }

        fun load() {
            viewModelScope.launch(Dispatchers.IO) {
                val rows = runCatching { repository.getImportCountsByDay() }.getOrDefault(emptyList())
                val counts = HashMap<Long, Int>(rows.size * 2)
                var total = 0L
                // SQL 已按「入库日」分组并给出 epochDay，这里只做搬运；日期换算只在一处完成。
                rows.forEach { row ->
                    val epochDay = row.epochDay.toLong()
                    counts[epochDay] = (counts[epochDay] ?: 0) + row.count
                    total += row.count
                }
                val today = todayEpochDay()
                val todayWeekday = weekdayOf(today)
                // 53 列，最后一列是本周；每列的首行都是周一
                val startDay = today - todayWeekday - 52L * 7L
                val last30 = (today - 29L..today).sumOf { counts[it] ?: 0 }
                // 热力图下方的「单个文件大小分布」：按分类取全部 size，在 IO 线程算完直方图即丢弃。
                // 不抽样 —— 抽样会让「共 N 个文件」与各档计数都变成样本数，不再反映真实数据。
                val sizeCategories =
                    listOf(
                        CabinetManager.CAT_IMAGES,
                        CabinetManager.CAT_VIDEOS,
                        CabinetManager.CAT_BILI_VIDEOS,
                        CabinetManager.CAT_AUDIOS,
                        CabinetManager.CAT_TEXTS,
                        CabinetManager.CAT_OTHERS,
                        CabinetManager.CAT_PJM,
                    )
                val sizeHistograms =
                    sizeCategories.associateWith { category ->
                        // getSizesByCategory 会把该分类的 size 全部读出来（可能上万行）。逐个分类顺序处理，
                        // 算完直方图后列表即可回收，峰值内存只有单个分类的全量列表。
                        buildSizeHistogram(runCatching { repository.getSizesByCategory(category) }.getOrDefault(emptyList()))
                    }
                var current = 0
                var cursor = if ((counts[today] ?: 0) > 0) today else today - 1
                while ((counts[cursor] ?: 0) > 0) {
                    current++
                    cursor--
                }
                var longest = 0
                var run = 0
                var prev = Long.MIN_VALUE
                counts.keys.sorted().forEach { day ->
                    run = if (prev != Long.MIN_VALUE && day == prev + 1) run + 1 else 1
                    if (run > longest) longest = run
                    prev = day
                }
                _state.value =
                    HeatmapUiState(
                        counts = counts,
                        startDay = startDay,
                        today = today,
                        total = total,
                        last30 = last30,
                        currentStreak = current,
                        longestStreak = longest,
                        sizeHistograms = sizeHistograms,
                        isLoading = false,
                    )
            }
        }
    }

/**
 * 公历日期换算成自 1970-01-01 起的天数（Howard Hinnant 的 days_from_civil 算法）。
 */
internal fun epochDayOf(
    year: Int,
    month: Int,
    day: Int,
): Long {
    var y = year
    var m = month
    if (m <= 2) {
        y -= 1
        m += 12
    }
    val era = (if (y >= 0) y else y - 399) / 400
    val yoe = y - era * 400
    val doy = (153 * (m - 3 + (if (m > 2) 0 else 12)) + 2) / 5 + day - 1
    val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
    return (era * 146097 + doe - 719468).toLong()
}

/**
 * 星期几，周一为 0、周日为 6。
 */
internal fun weekdayOf(epochDay: Long): Int = ((((epochDay + 3) % 7) + 7) % 7).toInt()

internal fun todayEpochDay(): Long {
    val cal = Calendar.getInstance()
    return epochDayOf(cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH))
}

/**
 * 把 epochDay 还原成 `yyyy-MM-dd`，供界面显示日期。
 */
internal fun formatEpochDay(epochDay: Long): String {
    // 反解：先粗算年，再逐月推进（范围只有几百年，循环最多 12 次）
    var y = (epochDay / 366.0).toInt() + 1970
    while (epochDayOf(y + 1, 1, 1) <= epochDay) y++
    while (epochDayOf(y, 1, 1) > epochDay) y--
    var m = 1
    while (m < 12 && epochDayOf(y, m + 1, 1) <= epochDay) m++
    val d = (epochDay - epochDayOf(y, m, 1)).toInt() + 1
    return String.format(Locale.US, "%04d-%02d-%02d", y, m, d)
}
