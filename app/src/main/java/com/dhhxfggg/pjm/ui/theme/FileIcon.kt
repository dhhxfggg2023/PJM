package com.dhhxfggg.pjm.ui.theme

import androidx.compose.ui.graphics.vector.ImageVector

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
): ImageVector =
    when (extension.lowercase()) {
        "jpg", "jpeg", "png", "gif", "webp" -> iconPack.fileImage
        "mp4", "avi", "mov", "mkv", "wmv", "flv", "webm" -> iconPack.fileVideo
        "mp3", "wav", "flac", "aac", "m4a" -> iconPack.fileAudio
        "pdf", "doc", "docx", "txt" -> iconPack.fileDoc
        "zip", "rar", "7z", "pjm" -> iconPack.fileArchive
        "apk" -> iconPack.fileApk
        else -> iconPack.fileGeneric
    }
