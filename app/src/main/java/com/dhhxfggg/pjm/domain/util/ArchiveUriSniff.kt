package com.dhhxfggg.pjm.domain.util

import android.content.Context
import android.net.Uri
import java.io.File

/** 失败分类用的魔数嗅探：file:// 直接读本地文件，content:// 走 ContentResolver。 */
internal object ArchiveUriSniff {
    fun looksLikeArchive(
        context: Context,
        uri: Uri,
    ): Boolean =
        if (uri.scheme == "file") {
            uri.path?.let { SevenZipUtils.looksLikeArchiveFile(File(it)) } ?: false
        } else {
            SevenZipUtils.looksLikeArchive(context, uri)
        }
}
