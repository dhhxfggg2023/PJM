package com.dhhxfggg.pjm.domain.agent

import com.dhhxfggg.pjm.data.db.AgentDao
import java.io.File

/** 回收站过期清理：按保留期分批删除物理文件与数据库行，绝不阻塞冷启动首帧。 */
class TrashSweeper(
    private val agentDao: AgentDao,
    private val retentionDays: Int = DEFAULT_RETENTION_DAYS,
    private val batchSize: Int = 100,
) {
    suspend fun sweep(
        vaultRoot: File,
        now: Long = System.currentTimeMillis(),
    ): Int {
        val cutoff = now - retentionDays.toLong() * 86_400_000L
        var total = 0
        while (true) {
            val rows = agentDao.trashPage(batchSize, 0).filter { (it.deletedAt ?: Long.MAX_VALUE) <= cutoff }
            if (rows.isEmpty()) break
            for (row in rows) {
                runCatching { File(vaultRoot, row.relativePath).takeIf { it.isFile }?.delete() }
            }
            val deleted = agentDao.deleteExpiredTrashRows(cutoff, batchSize)
            total += deleted
            if (deleted <= 0) break
        }
        return total
    }

    companion object {
        const val DEFAULT_RETENTION_DAYS: Int = 30
    }
}
