package com.dhhxfggg.pjm.domain.ai.tool

import com.dhhxfggg.pjm.data.db.AgentDao
import com.dhhxfggg.pjm.data.db.FileDao
import com.dhhxfggg.pjm.data.model.FileTagEntity
import com.dhhxfggg.pjm.data.model.TagEntity
import com.dhhxfggg.pjm.domain.agent.ActionJournal
import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 资源柜整理写工具：移动分类、打标签、软删除进回收站、恢复。
 * 所有写操作按 [ActionJournal] 记账，支持一键撤销；AI 删除永远只做软删除。
 */
@Singleton
class CabinetOrganizeTools
    @Inject
    constructor(
        private val fileDao: FileDao,
        private val agentDao: AgentDao,
    ) {
        suspend fun moveCategory(
            paths: List<String>,
            category: String,
            batchId: String = UUID.randomUUID().toString(),
        ): Result {
            if (category.isBlank()) return Result(false, 0, batchId, "分类不能为空")
            val entries = mutableListOf<ActionJournal.Entry>()
            var moved = 0
            for (path in paths) {
                val row = fileDao.findByRelativePath(path) ?: continue
                entries += ActionJournal.Entry("MOVE_CATEGORY", path, row.name + "\u0001" + row.category, row.name + "\u0001" + category)
                fileDao.updateCategory(path, category)
                moved++
            }
            ActionJournal(agentDao).record(batchId, "chat", "移动 $moved 个文件到 $category", entries)
            return Result(moved > 0, moved, batchId, null)
        }

        suspend fun manageTags(
            paths: List<String>,
            add: List<String>,
            remove: List<String>,
            batchId: String = UUID.randomUUID().toString(),
        ): Result {
            val entries = mutableListOf<ActionJournal.Entry>()
            var affected = 0
            for (path in paths) {
                val row = fileDao.findByRelativePath(path) ?: continue
                val before = agentDao.tagIdsOf(row.id)
                for (tagName in add) {
                    val tag = agentDao.tagByName(tagName) ?: TagEntity(name = tagName, createdAt = System.currentTimeMillis()).also { agentDao.insertTag(it) }
                    val id = tag.id.takeIf { it != 0L } ?: agentDao.tagByName(tagName)!!.id
                    agentDao.insertFileTags(listOf(FileTagEntity(row.id, id)))
                }
                if (remove.isNotEmpty()) {
                    val ids = agentDao.allTags().filter { it.name in remove }.map { it.id }
                    if (ids.isNotEmpty()) agentDao.removeFileTags(row.id, ids)
                }
                entries += ActionJournal.Entry("SET_TAGS", path, before.joinToString(","), agentDao.tagIdsOf(row.id).joinToString(","))
                affected++
            }
            ActionJournal(agentDao).record(batchId, "chat", "更新 $affected 个文件的标签", entries)
            return Result(affected > 0, affected, batchId, null)
        }

        /** 软删除进回收站：物理文件不动，随时可撤销。 */
        suspend fun trash(
            paths: List<String>,
            batchId: String = UUID.randomUUID().toString(),
        ): Result {
            val now = System.currentTimeMillis()
            val entries = mutableListOf<ActionJournal.Entry>()
            var trashed = 0
            for (path in paths) {
                val row = fileDao.findByRelativePath(path) ?: continue
                fileDao.markDeleted(path, now, row.category)
                entries += ActionJournal.Entry("SOFT_DELETE", path, row.category, null)
                trashed++
            }
            ActionJournal(agentDao).record(batchId, "chat", "移入回收站 $trashed 个文件", entries)
            return Result(trashed > 0, trashed, batchId, null)
        }

        suspend fun undo(batchId: String): Int = ActionJournal(agentDao).rollback(batchId)

        data class Result(
            val ok: Boolean,
            val affected: Int,
            val batchId: String,
            val error: String?,
        ) {
            fun toEnvelope(toolName: String): ToolEnvelope = OrganizeResultEnvelope.build(toolName, ok, affected, batchId, error)
        }
    }
