package com.dhhxfggg.pjm.domain.util

import java.io.File

/**
 * 音频显示名：用标签里的标题替换「文件名/机器名」。
 *
 * ### 为什么单独成一个对象
 * 入库时需要它（[IngestionEngine] 收尾阶段），历史数据回填也需要它
 * （[com.dhhxfggg.pjm.data.repository.FileRepositoryImpl.backfillAudioNames]）。
 * 两处必须用完全相同的判定规则，否则会出现「新导入的正常、老数据仍是 UUID」的割裂。
 *
 * ### 判定规则
 * · 标签标题为空 → 保留原名（很多文件的标签就是空的，此时文件名才是唯一线索）
 * · 原名已经是可读文件名 → 保留原名（用户自己起的名比标签更贴近他的记忆）
 * · 原名是机器名（UUID / 哈希 / 纯数字）→ 用标签标题
 */
object AudioLabeler {
    /** 标题长度上限：超过多半是整段歌词被误写进标签，截断以免撑爆列表布局 */
    internal const val MAX_TITLE_LENGTH = 120

    /**
     * 计算最终的音频显示名。
     *
     * @param rawName 当前名字（导入时的文件名，或数据库里已有的显示名）
     * @param title 从文件标签读到的标题，读不到时为 null
     * @param extension 扩展名（不含点），用于给纯标题补上后缀
     * @param isMachineName 判定「原名是否不可读」的谓词，由调用方传入以复用主流程规则
     */
    fun resolve(
        rawName: String,
        title: String?,
        extension: String,
        isMachineName: (String) -> Boolean,
    ): String {
        val trimmedRaw = rawName.trim()
        val cleanTitle = title?.trim()?.takeIf { it.isNotEmpty() } ?: return trimmedRaw
        // 原名可读就不动：用户从文件管理器看到的名字，比标签更符合他的预期
        val repaired = MojibakeNameRepair.repair(trimmedRaw)
        val looksMojibake = MojibakeNameRepair.looksMojibake(trimmedRaw)
        if (!looksMojibake && repaired.isNotEmpty() && !isMachineName(repaired)) return repaired
        if (looksMojibake && repaired != trimmedRaw && repaired.isNotEmpty() && !isMachineName(repaired)) return repaired
        val safeTitle = cleanTitle.take(MAX_TITLE_LENGTH)
        val ext = extension.lowercase().trim('.')
        return if (ext.isEmpty() || safeTitle.endsWith(".$ext", ignoreCase = true)) safeTitle else "$safeTitle.$ext"
    }

    /**
     * 从音频文件读取标签标题。
     *
     * 必须在这个文件的磁盘路径上读：资源柜里的文件是普通文件，
     * MediaMetadataRetriever 需要真实路径而不是 content:// URI。
     * 解析失败返回 null —— 标签读不出来不影响入库，只是显示名退化成文件名。
     */
    fun readTitle(file: File): String? {
        if (!file.exists() || file.length() <= 0L) return null
        // 先自己读 ID3v2：系统解析器遇到裁剪/合成的音频会整体返回 null，
        // 而标签字节其实是完好的 —— 那正是「播放器能看到名字、列表看不到」的成因。
        Id3TitleReader.readTitle(file)?.let { return it }
        val retriever = android.media.MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            retriever
                .extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_TITLE)
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }
}
