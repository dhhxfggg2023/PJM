package com.dhhxfggg.pjm.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.dhhxfggg.pjm.data.model.TakeoverJobEntity
import kotlinx.coroutines.flow.Flow

/**
 * 接管任务记录的读写入口。
 *
 * 失败计数用 [observeCountByStatus]（设置页的失败提示行）；
 * 去重用 [findByUri]（ContentObserver 会对同一次保存重复回调）。
 */
@Dao
interface TakeoverJobDao {
    /**
     * 登记一条任务。
     *
     * **不能用 [androidx.room.Upsert]**：Room 生成的 upsert 是
     * `UPDATE takeover_jobs SET uri=?,status=?,createdAt=? WHERE uri=?`，
     * 会把 createdAt 刷成当前时间。而 createdAt 正是失败记录的排序依据与
     * 7 天清理的判据（见 [pruneFinished]）：每次重新登记都刷新它，
     * 一个反复失败的文件就永远不会被清理，设置页的「N 个文件删不掉」
     * 也会一直挂着。
     *
     * 这里拆成两步：插入用 [Insert]（新行才带 createdAt），
     * 更新用 [updateStatus]（只改状态）。同一次登记重复执行不会刷新 createdAt。
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(job: TakeoverJobEntity)

    /**
     * 只更新状态，**保留**登记时记录的文件身份。
     *
     * createdAt 是失败记录的展示排序与 7 天清理的依据，用 upsert 重建整行会把它刷成当前时间。
     *
     * ### 为什么身份列不能在这里被覆盖
     * `size` / `lastModified` 是「这个路径上的文件是不是当初那个」的判据
     * （见 [com.dhhxfggg.pjm.domain.util.TakeoverIdentity]）。
     * v16→17 迁移专门加了这两列，就是为了堵住「用户删掉原图后用同名存了新图，
     * 旧账本行把新图当成删不掉的原文件直接删掉」这个数据销毁漏洞。
     *
     * 所以**状态流转不得清零身份**：一旦写回 0，
     * [TakeoverIdentity.isKnown] 变 false，sameFile 恒返回 true，
     * 目录深扫的自愈分支会把同名的新文件当成旧文件删掉 —— 正是迁移要堵的那个洞。
     *
     * 身份只在登记时写入一次（[register]），此后只读不改。
     */
    @Query("UPDATE takeover_jobs SET status = :status WHERE uri = :uri")
    suspend fun updateStatus(
        uri: String,
        status: String,
    )

    /**
     * 更新状态**并**记录文件身份。
     *
     * 只在登记时用（[register]）；之后的状态流转用 [updateStatus] 即可。
     */
    @Query(
        "UPDATE takeover_jobs SET status = :status, " +
            "size = CASE WHEN :size > 0 THEN :size ELSE size END, " +
            "lastModified = CASE WHEN :lastModified > 0 THEN :lastModified ELSE lastModified END " +
            "WHERE uri = :uri",
    )
    suspend fun updateStatusWithIdentity(
        uri: String,
        status: String,
        size: Long,
        lastModified: Long,
    )

    /**
     * 登记一条任务：先按主键插入（已存在则忽略），再更新状态与身份。
     *
     * 两步分开是有意的：插入负责「首次登记的时间」，更新负责「状态与身份」，
     * 合成一个 upsert 就会把 createdAt 一起刷掉。
     *
     * 两步必须在**同一个事务**里：中间被并发的删除/清理插进来的话，
     * 会出现「插入被忽略、更新也落空」或「状态与身份不同步」的中间态，
     * 账本行停在旧状态上，只能等超时自愈。
     */
    @Transaction
    suspend fun register(job: TakeoverJobEntity) {
        insertIfAbsent(job)
        updateStatusWithIdentity(
            uri = job.uri,
            status = job.status,
            size = job.size,
            lastModified = job.lastModified,
        )
    }

    @Query("SELECT * FROM takeover_jobs WHERE uri = :uri LIMIT 1")
    suspend fun findByUri(uri: String): TakeoverJobEntity?

    /**
     * 一次把同一文件可能存在的多个幂等键都查掉。
     *
     * 媒体库通道拿到的是 `content://media/...`，目录深扫拿到的是 `file:///storage/...`，
     * 只按其中一个键查会让同一文件在另一条通道里「看起来是新的」——入库两份。
     * 走主键（uri 是 PRIMARY KEY），代价与 [findByUri] 相同。
     */
    @Query("SELECT * FROM takeover_jobs WHERE uri IN (:keys) LIMIT 1")
    suspend fun findByAnyUri(keys: List<String>): TakeoverJobEntity?

    /** 删除单条记录：清掉进程被杀后残留的 PENDING 行，使其重新走完整入库流程 */
    @Query("DELETE FROM takeover_jobs WHERE uri = :uri")
    suspend fun deleteByUri(uri: String)

    /** CAS 删除：仅当当前状态仍等于期望状态时删除，避免抹掉别的通道刚写入的活跃 PENDING/DELETE_FAILED。 */
    @Query("DELETE FROM takeover_jobs WHERE uri = :uri AND status = :expectedStatus")
    suspend fun deleteByUriAndStatus(
        uri: String,
        expectedStatus: String,
    ): Int

    /** CAS 状态更新：仅当当前状态仍等于 fromStatus 时推进，返回受影响行数。 */
    @Query("UPDATE takeover_jobs SET status = :status WHERE uri = :uri AND status = :fromStatus")
    suspend fun updateStatusIfFrom(
        uri: String,
        fromStatus: String,
        status: String,
    ): Int

    /** 按状态统计的行数流（设置页的失败提示行） */
    @Query("SELECT COUNT(*) FROM takeover_jobs WHERE status = :status")
    fun observeCountByStatus(status: String): Flow<Int>

    /**
     * 清掉已收尾的记录，避免表随时间无限增长。
     *
     * 失败态（IMPORT_FAILED / DELETE_FAILED）同样只在 7 天内保留给用户查看与重试，超期一并清理。
     */
    @Query("DELETE FROM takeover_jobs WHERE status IN (:finishedStatuses) AND createdAt < :cutoff")
    suspend fun pruneFinished(
        finishedStatuses: List<String>,
        cutoff: Long,
    )

    /** 用户手动清掉失败记录（设置页的「清除失败记录」） */
    @Query("DELETE FROM takeover_jobs WHERE status IN (:statuses)")
    suspend fun clearByStatus(statuses: List<String>)

    /** 用户点击「立即重试」：仅把入库失败行复位为 PENDING，不触碰DELETE_FAILED。 */
    @Query("UPDATE takeover_jobs SET status = :toStatus WHERE status = :fromStatus")
    suspend fun resetImportFailuresToPending(
        fromStatus: String,
        toStatus: String,
    )

    /**
     * 前台确认删除成功后，把对应账本行从 DELETE_FAILED 改回 IMPORTED。
     *
     * 触发路径：用户在通知/弹窗里走系统授权删掉了原文件，但删除发生在 Activity 侧，
     * 后台扫描引擎不知道 —— 不回调这一步的话，设置页的「N 个文件删不掉」会一直挂着，
     * 直到 7 天后被 pruneFinished 清掉，用户以为删除没生效。
     */
    @Query("UPDATE takeover_jobs SET status = :status WHERE uri IN (:uris) AND status = :fromStatus")
    suspend fun updateStatusByUris(
        uris: List<String>,
        fromStatus: String,
        status: String,
    )
}
