package com.dhhxfggg.pjm.domain.util

import android.content.Context
import java.io.File

/**
 * 歌词文件定位。
 *
 * 库内文件的物理名带 UUID 尾缀（`歌名_0123456789abcdef.mp3`），
 * 因此磁盘上**不存在**「同名 .lrc」：音频与歌词是两个不同的 UUID，
 * 按物理名找歌词永远找不到 —— 歌词功能整条不可达（#196）。
 *
 * 唯一能对上的是**去掉 UUID 尾缀后的原名**：同一首歌的 .mp3 与 .lrc
 * 入库时拿到不同的 UUID，但原名相同。
 */
object LyricsLocator {
    /** 歌词文件扩展名 */
    private const val LRC_EXTENSION = ".lrc"

    /** 去掉物理名末尾的 UUID 尾缀，只留原名（含扩展名） */
    fun stripUuidSuffix(diskName: String): String = FileUtils.stripDiskSuffix(diskName)

    /** 取不含扩展名的原名：`歌名_0123456789abcdef.mp3` → `歌名` */
    fun baseKey(diskName: String): String = stripUuidSuffix(diskName).substringBeforeLast('.')

    /**
     * 在候选物理名里找出与音频同名的 .lrc。
     *
     * 纯函数，便于单测钉住「UUID 尾缀不同也能配上」这条规则。
     *
     * @param audioDiskName 音频的物理文件名
     * @param candidateNames 候选文件的物理文件名
     * @return 命中的 .lrc 物理文件名；没有则 null
     */
    fun matchLyricsName(
        audioDiskName: String,
        candidateNames: List<String>,
    ): String? {
        val key = baseKey(audioDiskName)
        if (key.isEmpty()) return null
        return candidateNames.firstOrNull { candidate ->
            candidate.endsWith(LRC_EXTENSION, ignoreCase = true) && baseKey(candidate) == key
        }
    }

    /**
     * 在资源柜里找到与音频配套的歌词文件。
     *
     * 歌词可能被归到任何分类（.lrc 不在文本扩展名表里，实际会落到 others），
     * 因此要跨分类目录找。只在用户打开歌词面板时调用一次，不是启动路径。
     *
     * @return 歌词文件；找不到返回 null（界面按「无歌词」处理）
     */
    fun findLyricsFile(
        context: Context,
        audioFile: File,
    ): File? {
        val key = baseKey(audioFile.name)
        if (key.isEmpty()) return null
        // 先看音频自己的目录：歌词与音频一起导入时通常落在同一个分类
        audioFile.parentFile
            ?.listFiles()
            ?.firstOrNull { isLyricsFor(it, key) }
            ?.let { return it }
        // 再扫其它分类目录
        val root = CabinetPaths.cabinetRoot(context)
        root.listFiles()?.forEach { dir ->
            if (!dir.isDirectory) return@forEach
            val hit = dir.listFiles()?.firstOrNull { isLyricsFor(it, key) }
            if (hit != null) return hit
        }
        return null
    }

    /** 该文件是不是这首歌的歌词 */
    private fun isLyricsFor(
        file: File,
        key: String,
    ): Boolean = file.isFile && file.name.endsWith(LRC_EXTENSION, ignoreCase = true) && baseKey(file.name) == key
}
