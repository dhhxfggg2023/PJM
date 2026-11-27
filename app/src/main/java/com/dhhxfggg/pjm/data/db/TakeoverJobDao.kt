package com.dhhxfggg.pjm.data.db

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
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
    @Upsert
    suspend fun upsert(job: TakeoverJobEntity)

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

    /**
     * 只改状态，保留 createdAt。
     *
     * createdAt 是失败记录的展示排序与 7 天清理的依据，用 [upsert] 重建整行会把它刷成当前时间。
     * 行必然已由 PENDING 插入过；未命中时影响 0 行且不报错。
     */
    @Query("UPDATE takeover_jobs SET status = :status WHERE uri = :uri")
    suspend fun updateStatus(
        uri: String,
        status: String,
    )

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
