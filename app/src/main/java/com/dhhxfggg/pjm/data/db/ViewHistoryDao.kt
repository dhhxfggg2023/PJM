package com.dhhxfggg.pjm.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.dhhxfggg.pjm.data.model.ViewHistoryEntity

/** 浏览历史 DAO，供发现页实现「没看过的优先」。 */
@Dao
interface ViewHistoryDao {
    /** 标记为已看；重复标记时覆盖 viewedAt，幂等 */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun markViewed(entity: ViewHistoryEntity)

    /**
     * 分类内未看过的 relativePath，即排除掉已有浏览记录的行。
     *
     * 用 NOT EXISTS 而不是 NOT IN：
     *  - NOT IN 对子查询需要物化（建临时表并做集合比较），数万行时开销明显；
     *  - NOT EXISTS 可以走 index_view_history 主键做反连接，且不会被 NULL 语义坑
     *    （子查询一旦出现 NULL，NOT IN 会静默返回空集）。
     */
    @Query(
        """
        SELECT f.relativePath FROM files AS f
        WHERE f.category = :category
        AND NOT EXISTS (
            SELECT 1 FROM view_history AS v WHERE v.relativePath = f.relativePath
        )
        """,
    )
    suspend fun getUnviewedPathsByCategory(category: String): List<String>

    /**
     * 取 [since] 之后浏览过的 relativePath。
     *
     * 只用于统计与诊断「本轮看过多少」，发现页判定「看过没有」一律以
     * [getUnviewedPathsByCategory] 为准（见 DiscoveryQueue 的类注释）。
     */
    @Query("SELECT relativePath FROM view_history WHERE viewedAt >= :since")
    suspend fun getViewedPathsSince(since: Long): List<String>

    /** 分类内看过的 relativePath，是 [getUnviewedPathsByCategory] 的补集 */
    @Query(
        """
        SELECT f.relativePath FROM files AS f
        WHERE f.category = :category
        AND f.relativePath IN (SELECT relativePath FROM view_history)
        """,
    )
    suspend fun getViewedPathsByCategory(category: String): List<String>

    /**
     * 清空单个分类的浏览记录，供发现页「看完一轮自动重来」。
     *
     * 必须限定分类：清全量会把其它分类看到一半的进度一起清掉。
     */
    @Query(
        """
        DELETE FROM view_history
        WHERE relativePath IN (SELECT relativePath FROM files WHERE category = :category)
        """,
    )
    suspend fun clearByCategory(category: String)

    /** 分类内总记录数 */
    @Query("SELECT COUNT(*) FROM files WHERE category = :category")
    suspend fun getCategoryCount(category: String): Int

    /** 已看记录总数，仅供统计与诊断 */
    @Query("SELECT COUNT(*) FROM view_history")
    suspend fun getViewedCount(): Int

    /** 清空全部浏览历史 */
    @Query("DELETE FROM view_history")
    suspend fun clearAll()

    /** 清理孤儿浏览记录：源文件已删除时调用，避免历史表随删除残留膨胀 */
    @Query("DELETE FROM view_history WHERE relativePath NOT IN (SELECT relativePath FROM files)")
    suspend fun purgeOrphans()
}
