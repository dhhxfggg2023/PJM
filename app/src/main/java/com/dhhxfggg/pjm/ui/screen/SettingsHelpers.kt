package com.dhhxfggg.pjm.ui.screen

import android.app.Activity
import android.content.Context
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import com.composables.icons.lucide.*
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.domain.util.ShareUtils
import java.io.File

// 设置页里与界面状态无关的两个动作：随机分享与背景图复制。
//
// 两者都是「一次调用、结果通过提示条告知」，不持有组合状态，
// 因此可以独立于界面文件存在，也便于单独审阅失败路径。

/**
 * 把随机抽取到的源文件交给系统分享。
 *
 * 与「打包成 .pjm」的区别只在最后一步：这里不改动文件字节，接收方拿到的是原始图片。
 * 读权限通过 [ShareUtils]（FileProvider + ClipData）授予，直接传 `file://` 在
 * Android 7+ 会抛 FileUriExposedException。
 *
 * 抽到但已不在磁盘上的会先提示，避免出现「以为发了 N 张、实际少了」的错觉。
 */
internal fun shareRandomPickedFiles(
    activity: Activity?,
    filePaths: List<String>,
    skipped: Int,
) {
    if (activity == null || filePaths.isEmpty()) return
    if (skipped > 0) {
        AppNoticeBus.info(title = activity.getString(R.string.toast_random_share_skipped, skipped))
    }
    val (uris, failed) = ShareUtils.toShareUris(activity, filePaths.map(::File))
    if (failed.isNotEmpty()) {
        AppNoticeBus.warning(title = activity.getString(R.string.toast_share_partial_failed, failed.size))
    }
    val chooser =
        ShareUtils.createShareChooser(
            activity,
            uris,
            activity.getString(R.string.chooser_title_share_content),
        )
    if (chooser == null) {
        AppNoticeBus.warning(title = activity.getString(R.string.toast_share_nothing_available))
        return
    }
    runCatching { activity.startActivity(chooser) }
        .onFailure {
            PjmLogger.e("SettingsScreen", "No activity to handle share", it)
            AppNoticeBus.warning(title = activity.getString(R.string.toast_share_nothing_available))
        }
}

/**
 * 把用户选中的图片复制成新的背景文件。
 *
 * 失败时**不动旧背景**：只把这次写出来的半截/空文件删掉，由调用方保留旧背景、
 * 给出应用内提示。
 *
 * 单独校验「文件非空」的原因：openInputStream 返回 null、或复制中途失败时，
 * 目标文件可能已经存在却只有 0 字节 —— 把它当成成功写进设置，
 * 用户的背景就变成一张空图。
 *
 * @return null 表示新文件已就位、可以作为新背景；
 *         非 null 表示失败，原因文本可能为空串（失败但没有异常信息）
 */
internal fun copyBackgroundImage(
    context: Context,
    source: Uri,
    target: File,
): String? =
    try {
        val input = context.contentResolver.openInputStream(source)
        if (input == null) {
            PjmLogger.w("SettingsScreen", "背景图读取失败：openInputStream 返回 null")
            target.delete()
            ""
        } else {
            input.use { stream ->
                target.outputStream().use { output -> stream.copyTo(output) }
            }
            if (target.length() > 0L) {
                null
            } else {
                PjmLogger.w("SettingsScreen", "背景图复制结果为空文件：${target.name}")
                target.delete()
                ""
            }
        }
    } catch (e: Exception) {
        PjmLogger.e("SettingsScreen", "Failed to copy background image", e)
        // 半截文件留着会被当成有效背景，这里一并清掉
        target.delete()
        e.message ?: ""
    }
