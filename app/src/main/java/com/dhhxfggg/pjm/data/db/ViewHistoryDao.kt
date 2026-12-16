package com.dhhxfggg.pjm.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.dhhxfggg.pjm.data.model.ViewHistoryEntity

/**
 * 「还没看过的路径」这一行的投影：除了路径还要带上 files.id —— 分页游标靠它续查。
 *
 * 只是查询结果的投影，不是 Room 实体，不参与建表。
 */
data class UnviewedPathRow(
    val id: Long,
    val relativePath: String,
)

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
     * 分页取分类内「还没有浏览记录」的路径。
     *
     * 发现页每次只消费一小批（几十条），却每次都把整分类的未看路径
     * 一次性读进内存（#17）：一个分类几万条时就是几万条 String，
     * 而实际消费掉的只有几十条。
     *
     * 分页用**键集游标**（files.id）而不是 OFFSET：「没看过」的集合会随着用户浏览
     * 不断缩小（看过的行被排除在外），OFFSET 记的是当前集合里的位置，
     * 集合一变位置就漂移 —— 会整段跳过没看过的行；`id > 游标` 与集合变化无关，
     * 一轮里每一行只会被走到一次（#D1）。
     *
     * @param category 分类
     * @param afterId 键集游标：只取 files.id 大于它的行（第一页传 0）
     * @param limit 本批最多取多少条
     */
    @Query(
        """
        SELECT f.id AS id, f.relativePath AS relativePath FROM files AS f
        WHERE f.category = :category
        AND f.id > :afterId
        AND NOT EXISTS (
            SELECT 1 FROM view_history AS v WHERE v.relativePath = f.relativePath
        )
        ORDER BY f.id ASC
        LIMIT :limit
        """,
    )
    suspend fun getUnviewedPathsByCategoryPaged(
        category: String,
        afterId: Long,
        limit: Int,
    ): List<UnviewedPathRow>

    /**
     * 分类内「还没有浏览记录」的条数。
     *
     * 判定「一轮是否走完」必须用 COUNT，不能看「某一页是不是空的」：
     * 没看过的行超过一页时，被 LIMIT 截断的那一页永远不为空，
     * 用它判定会让大分类永远走不完一轮、一轮的内容也永远翻不到底（#D1）。
     *
     * 用与 [getUnviewedPathsByCategory] 相同的 NOT EXISTS 反连接，
     * 保证「没看过」只有一处定义。
     */
    @Query(
        """
        SELECT COUNT(*) FROM files AS f
        WHERE f.category = :category
        AND NOT EXISTS (
            SELECT 1 FROM view_history AS v WHERE v.relativePath = f.relativePath
        )
        """,
    )
    suspend fun getUnviewedCountByCategory(category: String): Int

    /**
     * 取 [since] 之后浏览过的 relativePath。
     *
     * 只用于统计与诊断「本轮看过多少」，发现页判定「看过没有」一律以
     * [getUnviewedPathsByCategory] 为准（见 DiscoveryQueue 的类注释）。
     */
    @Query("SELECT relativePath FROM view_history WHERE viewedAt >= :since")
    suspend fun getViewedPathsSince(since: Long): List<String>

    /**
     * 分类内看过的 relativePath，是 [getUnviewedPathsByCategory] 的补集。
     *
     * ### 为什么是 JOIN 而不是 `IN (SELECT …)`
     * 两边的主键都是 `relativePath`，JOIN 的结果与 `IN` 完全相同（不会多出行），
     * 但 `IN (子查询)` 让优化器多一步「把它当表还是当集合」，实测计划里会走
     * 临时 B 树；改成等值 JOIN 后直接用两边的索引。
     *
     * ### 为什么封顶 1 万条
     * 只用于发现页重建时播种本次会话去重集合（DiscoveryQueue 上限同为 1 万）；
     * 数万条已看路径一次性读进内存是大分类长会话后的峰值来源，且超过上限的部分
     * 本来也进不了队列。按 viewedAt 倒序取最近的，留着最可能被再次推到的那些。
     */
    @Query(
        """
        SELECT f.relativePath FROM files AS f
        INNER JOIN view_history AS h ON h.relativePath = f.relativePath
        WHERE f.category = :category
        ORDER BY h.viewedAt DESC
        LIMIT 10000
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

    // 分类内总记录数：与 [FileDao.getCountByCategory] 的查询完全相同（#19），
    // 直接删除本方法，调用方一律用 FileDao 的版本，避免两处漂移。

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
