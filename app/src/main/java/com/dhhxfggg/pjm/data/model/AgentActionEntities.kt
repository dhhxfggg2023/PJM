package com.dhhxfggg.pjm.data.model

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** AI 操作批次：一次工具/插件/自动化执行的可撤销记账单元。 */
@Entity(
    tableName = "agent_action_batches",
    indices = [Index(value = ["createdAt"])],
)
data class AgentActionBatchEntity(
    @PrimaryKey val batchId: String,
    val source: String,
    val summary: String,
    val status: String,
    val createdAt: Long,
)

/** 单条操作的前后快照；reversible=false 时不允许撤销。 */
@Entity(
    tableName = "agent_action_items",
    indices = [Index(value = ["batchId"])],
)
data class AgentActionItemEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val batchId: String,
    val actionType: String,
    val targetPath: String,
    val beforeJson: String?,
    val afterJson: String?,
    val reversible: Boolean,
)
