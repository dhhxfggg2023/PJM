package com.dhhxfggg.pjm.ui.screen.viewer

import android.content.Context
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.ui.geometry.Offset
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.domain.util.ShareUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 文件库的无状态动作与命中测试：不含任何 Compose 状态，只处理文件与坐标。
 *
 * 哪些类型交给应用内查看器（其余走系统应用）。
 */
internal fun isViewerSupported(entity: FileEntity): Boolean =
    entity.isImage ||
        FileUtils.isVideoFile(entity.name) ||
        FileUtils.isAudioFile(entity.name) ||
        FileUtils.isTextFile(entity.name)

/**
 * 用系统应用打开文件。
 *
 * 先用规范化显示名生成可分享文件（硬链接零拷贝，小文件走复制），
 * 外部应用看到的是规范名，磁盘原件不动。
 */
internal suspend fun openFile(
    context: Context,
    fileEntity: FileEntity,
) {
    // obtainNamedShareFile 会遍历 cacheDir 并有最多 256MB 的复制兜底，
    // 在 onClick（主线程）直接调用时大文件会 ANR，因此放到 IO 线程。
    val file =
        withContext(Dispatchers.IO) { FileUtils.obtainNamedShareFile(context, fileEntity) }
    withContext(Dispatchers.Main) { FileUtils.openFileWithSystemApp(context, file) }
}

/**
 * 通过系统分享面板分享已解析成命名文件的条目。
 *
 * MIME 由 [ShareUtils] 依据真实文件类型推导（图片走图片大类通配，而非全通配）。
 * 用全通配类型会让 QQ、微信把多选图片当成「文件」而不是图片发送。
 *
 * @param shareFiles 已生成的可分享文件
 */
internal fun shareFiles(
    context: Context,
    files: List<File>,
    chooserTitle: String,
    packFiles: (List<File>) -> File? = { null },
) {
    if (files.isEmpty()) return
    val (chooser, packed) =
        ShareUtils.createShareChooserWithPacking(context, files, chooserTitle, packFiles)
    if (packed) {
        AppNoticeBus.info(title = context.getString(R.string.toast_share_packed))
    } else {
        val (_, failed) = ShareUtils.toShareUris(context, files)
        if (failed.isNotEmpty()) {
            AppNoticeBus.warning(title = context.getString(R.string.toast_share_partial_failed, failed.size))
        }
    }
    if (chooser == null) {
        AppNoticeBus.warning(title = context.getString(R.string.toast_share_nothing_available))
        return
    }
    runCatching { context.startActivity(chooser) }
        .onFailure {
            PjmLogger.e("FileViewer", "No activity to handle share", it)
            AppNoticeBus.warning(title = context.getString(R.string.toast_share_nothing_available))
        }
}

/** 网格模式：触点坐标 → 条目下标（跨表头/空白返回 null） */
internal fun gridIndexAt(
    state: LazyGridState,
    position: Offset,
): Int? =
    state.layoutInfo.visibleItemsInfo
        .firstOrNull { item ->
            position.x >= item.offset.x &&
                position.x <= item.offset.x + item.size.width &&
                position.y >= item.offset.y &&
                position.y <= item.offset.y + item.size.height
        }?.index

/** 列表模式：触点坐标 → 条目下标（LazyListItemInfo 只有纵向偏移） */
internal fun listIndexAt(
    state: LazyListState,
    position: Offset,
): Int? =
    state.layoutInfo.visibleItemsInfo
        .firstOrNull { item ->
            position.y >= item.offset && position.y <= item.offset + item.size
        }?.index
