package com.dhhxfggg.pjm.domain.transfer

import com.dhhxfggg.pjm.data.model.FileEntity
import java.util.Date

/**
 * 续传计划：发送前先向电脑端查询已有文件键（category|uuid），只把未传过的文件放进本批。
 * 旧版电脑端无 /api/pc/pushed 或查询失败时返回全量，仍由电脑端逐文件裁决。
 */
object PushResumeFilter {
    fun keyOf(entity: FileEntity): String = entity.category + "|" + entity.relativePath.substringAfterLast('/').substringBeforeLast('.')

    fun pendingKeys(
        keys: List<String>,
        pushedOnPc: Set<String>?,
    ): List<String> = if (pushedOnPc == null) keys else keys.filterNot { it in pushedOnPc }

    fun pending(
        client: PcLinkClient,
        all: List<FileEntity>,
        dates: List<String> = emptyList(),
    ): List<FileEntity> {
        val pushed =
            runCatching {
                val arr = org.json.JSONArray(client.get("/api/pc/pushed"))
                (0 until arr.length()).mapTo(HashSet()) { arr.getString(it) }
            }.getOrNull() ?: return all
        return all.filter { entity ->
            val stamp = entity.importedAt.takeIf { it > 0 } ?: entity.lastModified
            val day = PcLinkClient.DATE_FORMAT.format(Date(stamp))
            (dates.isEmpty() || day in dates) && keyOf(entity) !in pushed
        }
    }
}
