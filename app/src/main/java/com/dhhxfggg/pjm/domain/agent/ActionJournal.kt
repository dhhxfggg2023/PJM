package com.dhhxfggg.pjm.domain.agent

import com.dhhxfggg.pjm.data.db.AgentDao
import com.dhhxfggg.pjm.data.model.AgentActionBatchEntity
import com.dhhxfggg.pjm.data.model.AgentActionItemEntity

/** 操作账本写入器：把一次 AI 写操作的每项前后快照记入同一批次，供一键回滚。 */
class ActionJournal(
    private val dao: AgentDao,
) {
    suspend fun record(
        batchId: String,
        source: String,
        summary: String,
        items: List<Entry>,
        now: Long = System.currentTimeMillis(),
    ) {
        if (items.isEmpty()) return
        dao.insertBatch(AgentActionBatchEntity(batchId, source, summary, "APPLIED", now))
        dao.insertItems(
            items.map {
                AgentActionItemEntity(
                    batchId = batchId,
                    actionType = it.actionType,
                    targetPath = it.targetPath,
                    beforeJson = it.beforeJson,
                    afterJson = it.afterJson,
                    reversible = it.reversible,
                )
            },
        )
    }

    suspend fun rollback(batchId: String): Int = dao.rollbackBatch(batchId)

    data class Entry(
        val actionType: String,
        val targetPath: String,
        val beforeJson: String?,
        val afterJson: String?,
        val reversible: Boolean = true,
    )
}
