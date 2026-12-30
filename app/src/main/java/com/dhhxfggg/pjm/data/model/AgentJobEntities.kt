package com.dhhxfggg.pjm.data.model

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** 后台长任务队列；进程重启后遗留 RUNNING 由运行器置为 PAUSED 供一键续跑。 */
@Entity(
    tableName = "agent_jobs",
    indices = [Index(value = ["status", "createdAt"])],
)
data class AgentJobEntity(
    @PrimaryKey val jobId: String,
    val kind: String,
    val title: String,
    val targetId: String?,
    val payloadJson: String,
    val status: String,
    val progressDone: Int = 0,
    val progressTotal: Int = 0,
    val lastMessage: String? = null,
    val resultJson: String? = null,
    val actionBatchId: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
)

/** 自动化规则；永不自动静默删除，连续失败 3 次自动停用。 */
@Entity(
    tableName = "agent_automations",
    indices = [Index(value = ["enabled"])],
)
data class AgentAutomationEntity(
    @PrimaryKey val id: String,
    val name: String,
    val enabled: Boolean,
    val triggerType: String,
    val triggerConfigJson: String,
    val pluginId: String?,
    val inputTemplateJson: String?,
    val lastRunAt: Long? = null,
    val lastStatus: String? = null,
    val consecutiveFailures: Int = 0,
    val wifiOnly: Boolean = true,
    val createdAt: Long,
)
