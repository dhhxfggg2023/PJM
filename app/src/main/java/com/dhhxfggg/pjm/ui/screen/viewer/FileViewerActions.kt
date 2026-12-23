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
 * 拖选时手指停在边缘要自动滚动的方向与速度。
 *
 * 返回值为每帧要滚的像素数；0 表示不滚。[edgeSize] 是判定为“边缘”的带宽（px），
 * 越靠近边缘滚得越快，但始终封顶在 [maxSpeedPx]，避免一帧跳过半屏。
 */
internal fun dragScrollDelta(
    finger: Float,
    min: Float,
    max: Float,
    edgeSize: Float,
    maxSpeedPx: Float,
): Float {
    if (max <= min || edgeSize <= 0f) return 0f
    val zone = minOf(edgeSize, (max - min) / 2f)
    return when {
        finger < min + zone -> {
            val depth = ((min + zone) - finger).coerceIn(0f, zone)
            -maxSpeedPx * (depth / zone)
        }
        finger > max - zone -> {
            val depth = (finger - (max - zone)).coerceIn(0f, zone)
            maxSpeedPx * (depth / zone)
        }
        else -> 0f
    }
}

/**
 * 哪些类型交给应用内查看器（其余走系统应用）。
 *
 * 压缩包也算「可查看」：进去能列目录、图片与文本可直接预览。
 * 只有 tar/gz/bz2/xz 不在内 —— 那几种没有列目录能力，进去只会是空列表，
 * 反而误导用户以为包是空的。
 *
 * PDF 与 APK 各有自己的页面：前者按页渲染，后者解析清单展示包名/版本/权限。
 * 两者都必须在这里放行，否则列表里点不开，只能退回系统应用。
 */
internal fun isViewerSupported(entity: FileEntity): Boolean =
    entity.isImage ||
        FileUtils.isVideoFile(entity.name) ||
        FileUtils.isAudioFile(entity.name) ||
        FileUtils.isTextFile(entity.name) ||
        FileUtils.isPdfFile(entity.name) ||
        FileUtils.isApkFile(entity.name) ||
        isBrowsableArchive(entity.name)

/**
 * 文件条目点击动作（O11 从 `FileViewerScreen` 抽出）。
 *
 * 把「读最新批量模式 / 进详情 / 打开外部应用」集中到一个闭包里只创建一次，
 * 避免 LazyGrid / LazyColumn 每个可见格子在每次重组时各建一个新 lambda。
 */
internal fun fileItemClickAction(
    isBatchMode: () -> Boolean,
    onToggleSelection: (FileEntity) -> Unit,
    onShowDetails: (FileEntity) -> Unit,
    onOpenMedia: (String) -> Unit,
    onOpenExternal: (FileEntity) -> Unit,
): (FileEntity) -> Unit =
    { entity ->
        when {
            isBatchMode() -> onToggleSelection(entity)
            entity.extension == "pjm" -> onShowDetails(entity)
            isViewerSupported(entity) -> onOpenMedia(entity.relativePath)
            else -> onOpenExternal(entity)
        }
    }

/**
 * 是否是可应用内浏览的压缩包（zip / 7z / rar）。
 *
 * 与 [FileUtils.isArchiveFile] 的区别：那个包含 tar/gz/bz2/xz（用于入库分类），
 * 这里只认能列目录的三种。
 */
internal fun isBrowsableArchive(fileName: String): Boolean {
    val ext = fileName.substringAfterLast('.', "").lowercase()
    return ext == "zip" || ext == "7z" || ext == "rar"
}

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
    val (chooser, packed, failed) =
        ShareUtils.createShareChooserWithPacking(context, files, chooserTitle, packFiles)
    if (packed) {
        AppNoticeBus.info(title = context.getString(R.string.toast_share_packed))
    } else if (failed.isNotEmpty()) {
        // 失败名单与「实际发出去的那一批」来自同一次计算，不会对不上。
        // 以前这里为了拿名单会再调一次 toShareUris —— 同一批文件走两遍 Provider，
        // 上百项时白花一遍开销，两次结果之间文件状态变了还会矛盾。
        AppNoticeBus.warning(title = context.getString(R.string.toast_share_partial_failed, failed.size))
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

/**
 * 直接分享原文件：在 IO 线程按规范显示名生成可分享副本（磁盘原件不动），再拉起系统分享面板。
 */
internal suspend fun shareNamedFiles(
    context: Context,
    entities: List<FileEntity>,
    chooserTitle: String,
) {
    val namedFiles =
        withContext(Dispatchers.IO) {
            entities.map { FileUtils.obtainNamedShareFile(context, it) }
        }
    shareFiles(context, namedFiles, chooserTitle)
}

/**
 * 导出到公共相册/下载目录：逐个用规范显示名落盘，返回成功数量。
 *
 * 调用方据此区分全部失败、部分成功与全部成功，不能只看最后一条的结果。
 */
internal suspend fun exportNamedFilesToPublic(
    context: Context,
    entities: List<FileEntity>,
): Int =
    withContext(Dispatchers.IO) {
        var count = 0
        entities.forEach { entity ->
            val named = FileUtils.obtainNamedShareFile(context, entity)
            if (FileUtils.exportToPublicDirectory(context, named, FileUtils.normalizedDisplayName(entity))) {
                count++
            }
        }
        count
    }

/** 导出结果提示：全部失败 / 部分成功 / 全部成功三档，纯函数便于单测钉住 */
internal fun exportResultNotice(
    count: Int,
    total: Int,
    failedMsg: String,
    partialTemplate: String,
    successMsg: String,
): String =
    when {
        count == 0 -> failedMsg
        count < total -> String.format(java.util.Locale.US, partialTemplate, count, total)
        else -> successMsg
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
