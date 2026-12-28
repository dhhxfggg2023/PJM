package com.dhhxfggg.pjm.ui.screen.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.media3.common.util.UnstableApi
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.ui.component.DialogWindowSecurityEffect
import com.dhhxfggg.pjm.ui.screen.AudioViewer
import com.dhhxfggg.pjm.ui.screen.VideoPage
import com.dhhxfggg.pjm.ui.screen.ViewerTopBar
import com.dhhxfggg.pjm.ui.screen.ZoomableImagePage
import com.dhhxfggg.pjm.ui.screen.viewer.ApkInfoScreen
import com.dhhxfggg.pjm.ui.screen.viewer.ArchiveBrowserScreen
import com.dhhxfggg.pjm.ui.screen.viewer.PdfViewerScreen
import com.dhhxfggg.pjm.ui.screen.viewer.isBrowsableArchive
import com.dhhxfggg.pjm.ui.theme.DarkColorScheme
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.viewmodel.AttachmentUi
import java.io.File

/**
 * 点开附件之后的全屏查看器。
 *
 * ### 为什么用 Dialog 而不是导航到媒体页
 * 两个理由，都是硬约束：
 * 1. **媒体页要按分类取同组文件**才能左右滑。它在库里的做法是「查整个分类」——
 *    聊天里点开一张图就顺带查几万行，而用户根本不需要在聊天里左右滑。
 * 2. 聊天是底部页签之一。页内铺一层全屏内容盖不住底栏，
 *    看图看视频时会露出一条导航栏；[Dialog] 是独立窗口，天然全屏。
 *
 * ### 为什么复用现成的查看器
 * 图片缩放、视频手势、音频播放器、PDF 分页、压缩包浏览在库里都已经有一份，
 * 且都经过真机调整。这里再写一套的话，两套迟早长得不一样 ——
 * 「同一个文件从库里点开和从聊天点开不是同一个界面」是最难解释的那种不一致。
 */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun AttachmentViewerDialog(
    item: AttachmentUi,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val file: File? =
        remember(item) {
            item.localFile
                ?: item.cabinetFile?.let { CabinetManager.getFileFromEntity(context, it) }
        }
    val title = item.name

    Dialog(
        onDismissRequest = onDismiss,
        // 全屏：默认宽度是「卡片式弹窗」，看图会被裁成一小块
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        DialogWindowSecurityEffect(window = (LocalView.current.parent as? DialogWindowProvider)?.window, enableBlur = false)
        // 与库内查看器同一套深色底：图片、视频、PDF 都需要中性背景，
        // 而深色配色能让按钮/文字压在黑上没有对比度问题。
        MaterialTheme(colorScheme = DarkColorScheme) {
            Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
                if (file == null) {
                    Text(
                        text = stringResource(R.string.chat_attachment_missing),
                        color = Color.White,
                        modifier = Modifier.align(Alignment.Center).padding(PjmSpacing.Panel),
                    )
                    return@Box
                }
                when {
                    item.kind == com.dhhxfggg.pjm.domain.ai.ChatAttachment.Kind.Image ->
                        ZoomableImagePage(file = file)

                    FileUtils.isVideoFile(title) ->
                        // relativePath 只用于「记住播放位置」，本地附件没有库内路径，
                        // 用文件名当键即可（同一份文件在聊天里就一条）
                        VideoPage(
                            file = file,
                            relativePath = item.model.relativePath ?: ("chat:" + title),
                            isActive = true,
                        )

                    FileUtils.isAudioFile(title) ->
                        AudioViewer(
                            file = file,
                            title = title,
                            // 空队列 = 只播这一首。AudioViewer 里对空队列取了兜底，
                            // 不会出现「点开一首却去播别的」
                            queue = emptyList(),
                            startIndex = 0,
                            onBack = onDismiss,
                        )

                    FileUtils.isPdfFile(title) ->
                        PdfViewerScreen(file = file, title = title, onBack = onDismiss)

                    FileUtils.isTextFile(title) ->
                        com.dhhxfggg.pjm.ui.screen.ReaderScreen(
                            file = file,
                            title = title,
                            onBack = onDismiss,
                        )
                    FileUtils.isApkFile(title) ->
                        ApkInfoScreen(file = file, title = title, onBack = onDismiss)

                    isBrowsableArchive(title) ->
                        ArchiveBrowserScreen(archive = file, title = title, onBack = onDismiss)

                    else -> {
                        // 打不开的类型：如实说，并给一个「用别的应用打开」的出口。
                        // 假装能预览只会让用户对着空白屏点半天。
                        Text(
                            text = stringResource(R.string.chat_attachment_unsupported),
                            color = Color.White,
                            modifier = Modifier.align(Alignment.Center).padding(PjmSpacing.Panel),
                        )
                    }
                }
                // 图片由一个可缩放的视图承载，没有自带顶栏，这里补一个。
                // 视频/音频/PDF/文本/压缩包各自的查看器都有自己的返回按钮，不重复画。
                if (item.kind == com.dhhxfggg.pjm.domain.ai.ChatAttachment.Kind.Image) {
                    ViewerTopBar(
                        title = title,
                        onBack = onDismiss,
                        modifier = Modifier.align(Alignment.TopCenter),
                    )
                }
            }
        }
    }
}
