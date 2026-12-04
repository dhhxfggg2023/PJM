package com.dhhxfggg.pjm.data.db

import androidx.room.ColumnInfo

/**
 * 入库热力图的单日聚合结果。
 *
 * @param epochDay 入库日（本地时区，自 1970-01-01 起的天数）。用整数而不是
 *   `yyyy-MM-dd` 字符串：聚合与排序都在 SQL 里按这一列完成，索引才有意义；
 *   需要可读日期时由界面层用 [com.dhhxfggg.pjm.ui.viewmodel.formatEpochDay] 转换。
 * @param count 当天入库的文件数
 */
data class ImportDayCount(
    @ColumnInfo(name = "epochDay") val epochDay: Int,
    val count: Int,
)
