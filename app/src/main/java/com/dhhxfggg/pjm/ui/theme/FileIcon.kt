package com.dhhxfggg.pjm.ui.theme

import androidx.compose.ui.graphics.vector.ImageVector
import com.dhhxfggg.pjm.domain.util.FileUtils

/**
 * 按扩展名挑选文件类型图标。
 *
 * 文件卡片与多选卡片共用同一套映射：两处各写一份时，新增一种扩展名很容易只改到其中一处，
 * 列表与多选视图就会对同一个文件显示不同图标。
 *
 * @param extension 不含点的扩展名，大小写不敏感
 * @param iconPack 当前图标包，由调用方通过 [rememberIconPack] 取得
 */
fun fileIconForExtension(
    extension: String,
    iconPack: IconPack,
): ImageVector {
    val ext = extension.lowercase()
    // 按 FileUtils 的集合族判定（#133）：
    // 此前这里自己写了一份扩展名映射，与 FileUtils.IMAGE_EXT/VIDEO_EXT/TEXT_EXT 两套规则并存
    // 且不一致（缺 m4v/3gp/heic/ts/md/json/xlsx…），
    // 同一文件在文件卡片与多选卡片会退化成通用图标。
    return when {
        ext in FileUtils.IMAGE_EXT -> iconPack.fileImage
        ext in FileUtils.VIDEO_EXT -> iconPack.fileVideo
        ext in FileUtils.AUDIO_EXT -> iconPack.fileAudio
        ext in FileUtils.TEXT_EXT -> iconPack.fileDoc
        ext == "pdf" || ext == "doc" || ext == "docx" -> iconPack.fileDoc
        ext == "apk" -> iconPack.fileApk
        FileUtils.isArchiveFile(ext) || ext == "pjm" -> iconPack.fileArchive
        else -> iconPack.fileGeneric
    }
}
