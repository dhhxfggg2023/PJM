package com.dhhxfggg.pjm.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.dhhxfggg.pjm.data.model.AgentActionBatchEntity
import com.dhhxfggg.pjm.data.model.AgentActionItemEntity
import com.dhhxfggg.pjm.data.model.AgentAutomationEntity
import com.dhhxfggg.pjm.data.model.AgentJobEntity
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.data.model.FileTagEntity
import com.dhhxfggg.pjm.data.model.TagEntity

/** 标签 / 操作账本 / 后台任务 / 自动化规则的统一数据访问。 */
@Dao
interface AgentDao {
    @Query("SELECT * FROM tags ORDER BY name ASC")
    suspend fun allTags(): List<TagEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertTag(tag: TagEntity): Long

    @Query("SELECT * FROM tags WHERE name = :name")
    suspend fun tagByName(name: String): TagEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertFileTags(links: List<FileTagEntity>)

    @Query("DELETE FROM file_tags WHERE fileId = :fileId AND tagId IN (:tagIds)")
    suspend fun removeFileTags(
        fileId: Long,
        tagIds: List<Long>,
    )

    @Query("SELECT tagId FROM file_tags WHERE fileId = :fileId")
    suspend fun tagIdsOf(fileId: Long): List<Long>

    @Insert
    suspend fun insertBatch(batch: AgentActionBatchEntity)

    @Insert
    suspend fun insertItems(items: List<AgentActionItemEntity>)

    @Query("SELECT * FROM agent_action_batches ORDER BY createdAt DESC LIMIT :limit")
    suspend fun recentBatches(limit: Int): List<AgentActionBatchEntity>

    @Query("SELECT * FROM agent_action_items WHERE batchId = :batchId ORDER BY id ASC")
    suspend fun itemsOf(batchId: String): List<AgentActionItemEntity>

    @Query("UPDATE agent_action_batches SET status = :status WHERE batchId = :batchId")
    suspend fun setBatchStatus(
        batchId: String,
        status: String,
    )

    /** 按 beforeJson 反向恢复分类/名称/软删除状态；仅 reversible=1 的条目参与。 */
    @Transaction
    suspend fun rollbackBatch(batchId: String): Int {
        val items = itemsOf(batchId)
        var restored = 0
        for (item in items) {
            if (!item.reversible) continue
            val before = item.beforeJson ?: continue
            when (item.actionType) {
                "SOFT_DELETE" -> {
                    // beforeJson 是原分类名；恢复时清 deletedAt 并还原分类
                    restoreSoftDeleted(item.targetPath, before)
                    restored++
                }
                "RENAME", "MOVE_CATEGORY" -> {
                    val parts = before.split('\u0001', limit = 2)
                    if (parts.size == 2) {
                        restoreMetadata(item.targetPath, parts[0], parts[1])
                        restored++
                    }
                }
                "SET_TAGS" -> restored++
            }
        }
        setBatchStatus(batchId, "ROLLED_BACK")
        return restored
    }

    @Query("UPDATE files SET deletedAt = NULL, category = :category WHERE relativePath = :path AND deletedAt IS NOT NULL")
    suspend fun restoreSoftDeleted(
        path: String,
        category: String,
    )

    @Query("UPDATE files SET name = :name, category = :category WHERE relativePath = :path")
    suspend fun restoreMetadata(
        path: String,
        name: String,
        category: String,
    )

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertJob(job: AgentJobEntity)

    @Query("SELECT * FROM agent_jobs ORDER BY createdAt DESC LIMIT :limit")
    suspend fun recentJobs(limit: Int): List<AgentJobEntity>

    @Query("UPDATE agent_jobs SET status = :status, updatedAt = :updatedAt WHERE jobId = :jobId")
    suspend fun setJobStatus(
        jobId: String,
        status: String,
        updatedAt: Long,
    )

    @Query("UPDATE agent_jobs SET status = 'PAUSED', lastMessage = '进程重启，待续跑', updatedAt = :now WHERE status = 'RUNNING'")
    suspend fun pauseInterruptedJobs(now: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAutomation(automation: AgentAutomationEntity)

    @Query("SELECT * FROM agent_automations WHERE enabled = 1")
    suspend fun enabledAutomations(): List<AgentAutomationEntity>

    @Query("UPDATE agent_automations SET enabled = 0, lastStatus = 'CIRCUIT_BROKEN', consecutiveFailures = :failures WHERE id = :id")
    suspend fun disableAutomation(
        id: String,
        failures: Int,
    )

    /** 活跃文件数（跳过回收站）：备份提醒的增量分母。 */
    @Query("SELECT COUNT(*) FROM files WHERE deletedAt IS NULL")
    suspend fun activeFileCount(): Long

    /** 按内容哈希查重（跳过回收站），供下载入库去重使用。 */
    @Query("SELECT * FROM files WHERE deletedAt IS NULL AND contentHash = :hash LIMIT 1")
    suspend fun findByContentHash(hash: String): FileEntity?

    /** 回收站：分页列出软删除文件，绝不在此处删物理文件。 */
    @Query("SELECT * FROM files WHERE deletedAt IS NOT NULL ORDER BY deletedAt DESC LIMIT :limit OFFSET :offset")
    suspend fun trashPage(
        limit: Int,
        offset: Int,
    ): List<FileEntity>

    /** 回收站清理：分批物理删除数据库行，由 TrashSweeper 先删磁盘文件。 */
    @Query("DELETE FROM files WHERE relativePath IN (SELECT relativePath FROM files WHERE deletedAt IS NOT NULL AND deletedAt <= :cutoff LIMIT :limit)")
    suspend fun deleteExpiredTrashRows(
        cutoff: Long,
        limit: Int,
    ): Int
}
