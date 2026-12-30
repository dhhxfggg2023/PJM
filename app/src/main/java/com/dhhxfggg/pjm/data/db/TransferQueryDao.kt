package com.dhhxfggg.pjm.data.db

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Query

/** 传输清单轻量投影：不查 contentHash / perceptualHash / extension 等重字段 */
data class TransferFileRow(
    @ColumnInfo(name = "id") val id: Long,
    @ColumnInfo(name = "relativePath") val relativePath: String,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "size") val size: Long,
    @ColumnInfo(name = "category") val category: String,
    @ColumnInfo(name = "lastModified") val lastModified: Long,
    @ColumnInfo(name = "importedAt") val importedAt: Long,
    @ColumnInfo(name = "isImage") val isImage: Boolean = false,
    @ColumnInfo(name = "extension") val extension: String = "",
) {
    fun toFileEntity(): com.dhhxfggg.pjm.data.model.FileEntity =
        com.dhhxfggg.pjm.data.model.FileEntity(
            id = id,
            relativePath = relativePath,
            name = name,
            size = size,
            category = category,
            lastModified = lastModified,
            isImage = isImage,
            extension = extension,
            contentHash = null,
            importedAt = importedAt,
            importedDay = importedDayEpoch(importedAt, lastModified),
        )

    private fun importedDayEpoch(
        ia: Long,
        lm: Long,
    ): Int {
        val ms = if (ia > 0L) ia else lm
        return Math
            .floorDiv(
                ms +
                    java.util.TimeZone
                        .getDefault()
                        .getOffset(ms),
                86_400_000L,
            ).toInt()
    }
}

/** 分类×入库日聚合摘要（供上传面板按分类筛选、按日期显示数量与体积） */
data class TransferDayCategorySummary(
    @ColumnInfo(name = "category") val category: String,
    @ColumnInfo(name = "epochDay") val epochDay: Int,
    @ColumnInfo(name = "cnt") val cnt: Int,
    @ColumnInfo(name = "bytes") val bytes: Long,
)

/**
 * 传输专用只读轻量 DAO：独立挂载在 AppDatabase 上，不改任何表结构、不升 Room 版本。
 * 用 SQL 聚合与键集分页代替「把整个分类/全表 FileEntity 读进手机内存」。
 */
@Dao
interface TransferQueryDao {
    /** 单分类轻量分页（走 index_files_category_id 复合索引，键集游标 id > afterId） */
    @Query(
        "SELECT id, relativePath, name, size, category, lastModified, importedAt, isImage, extension FROM files " +
            "WHERE category = :category AND id > :afterId ORDER BY id ASC LIMIT :limit",
    )
    suspend fun pageLightByCategory(
        category: String,
        afterId: Long,
        limit: Int,
    ): List<TransferFileRow>

    /** 多分类全部日期：键集游标 id > afterId */
    @Query(
        "SELECT id, relativePath, name, size, category, lastModified, importedAt, isImage, extension FROM files " +
            "WHERE id > :afterId AND category IN (:categories) ORDER BY id ASC LIMIT :limit",
    )
    suspend fun pageLightBySelectedCategories(
        categories: List<String>,
        afterId: Long,
        limit: Int,
    ): List<TransferFileRow>

    /** 多分类 + 非空日期集合 */
    @Query(
        "SELECT id, relativePath, name, size, category, lastModified, importedAt, isImage, extension FROM files " +
            "WHERE id > :afterId AND category IN (:categories) AND importedDay IN (:epochDays) ORDER BY id ASC LIMIT :limit",
    )
    suspend fun pageLightBySelectedCategoriesAndDays(
        categories: List<String>,
        epochDays: List<Int>,
        afterId: Long,
        limit: Int,
    ): List<TransferFileRow>

    /** 多分类 + 可选入库日集合过滤的轻量分页 */
    @Query(
        "SELECT id, relativePath, name, size, category, lastModified, importedAt, isImage, extension FROM files " +
            "WHERE id > :afterId AND category IN (:categories) AND importedDay IN (:epochDays) ORDER BY id ASC LIMIT :limit",
    )
    suspend fun pageLightByCategoriesAndDays(
        categories: List<String>,
        epochDays: List<Int>,
        afterId: Long,
        limit: Int,
    ): List<TransferFileRow>

    /** 多分类 + 入库日区间 [fromDay, toDay] 的轻量分页 */
    @Query(
        "SELECT id, relativePath, name, size, category, lastModified, importedAt, isImage, extension FROM files " +
            "WHERE id > :afterId AND category IN (:categories) AND importedDay BETWEEN :fromDay AND :toDay ORDER BY id ASC LIMIT :limit",
    )
    suspend fun pageLightByCategoriesAndDayRange(
        categories: List<String>,
        fromDay: Int,
        toDay: Int,
        afterId: Long,
        limit: Int,
    ): List<TransferFileRow>

    /** 全库（或指定多分类）轻量分页：供后台传输清单使用，每页 ≤1000 条 */
    @Query(
        "SELECT id, relativePath, name, size, category, lastModified, importedAt, isImage, extension FROM files " +
            "WHERE id > :afterId ORDER BY id ASC LIMIT :limit",
    )
    suspend fun pageLightAll(
        afterId: Long,
        limit: Int,
    ): List<TransferFileRow>

    /** 多分类 + 入库日区间 [fromDay, toDay]（固定参数数，绝不触发 SQLite 999 变量上限） */
    @Query(
        "SELECT id, relativePath, name, size, category, lastModified, importedAt, isImage, extension FROM files " +
            "WHERE id > :afterId AND category IN (:categories) AND importedDay >= :fromDay AND importedDay <= :toDay ORDER BY id ASC LIMIT :limit",
    )
    suspend fun pageLightBySelectedCategoriesAndRange(
        categories: List<String>,
        fromDay: Int,
        toDay: Int,
        afterId: Long,
        limit: Int,
    ): List<TransferFileRow>

    /** 全部出现过的入库日（不再写死 LIMIT 40 天，界面按月分组一次只渲染一个月） */
    @Query("SELECT DISTINCT importedDay FROM files WHERE deletedAt IS NULL ORDER BY importedDay DESC")
    suspend fun allImportDays(): List<Int>

    /** 全部入库日聚合（含体积），供「按日期选」界面直接显示每天多少文件、多少 MB */
    @Query("SELECT '' AS category, importedDay AS epochDay, COUNT(*) AS cnt, COALESCE(SUM(size), 0) AS bytes FROM files WHERE deletedAt IS NULL GROUP BY importedDay ORDER BY importedDay DESC")
    suspend fun dayTotals(): List<TransferDayCategorySummary>

    /** 指定日期集合内按分类聚合数量与体积（界面摘要栏实时显示选中的分类/日期共有多少、多大） */
    @Query("SELECT category AS category, importedDay AS epochDay, COUNT(*) AS cnt, COALESCE(SUM(size), 0) AS bytes FROM files WHERE deletedAt IS NULL GROUP BY category, importedDay")
    suspend fun summarizeAllDayCategoryPairs(): List<TransferDayCategorySummary>

    /** 全部日期的分类汇总（ALL 模式下摘要栏直接汇总，不读实体进内存） */
    @Query("SELECT category AS category, 0 AS epochDay, COUNT(*) AS cnt, COALESCE(SUM(size), 0) AS bytes FROM files WHERE deletedAt IS NULL GROUP BY category")
    suspend fun summarizeAllByCategory(): List<TransferDayCategorySummary>
}
