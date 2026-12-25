package com.dhhxfggg.pjm.ui.screen

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import com.composables.icons.lucide.*
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.ui.component.PjmCircularProgress
import com.dhhxfggg.pjm.ui.component.PjmEmptyState
import com.dhhxfggg.pjm.ui.screen.viewer.ApkInfoScreen
import com.dhhxfggg.pjm.ui.screen.viewer.ArchiveBrowserScreen
import com.dhhxfggg.pjm.ui.screen.viewer.PdfViewerScreen
import com.dhhxfggg.pjm.ui.screen.viewer.isBrowsableArchive
import com.dhhxfggg.pjm.ui.theme.PjmMotion
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.rememberIconPack
import com.dhhxfggg.pjm.ui.viewmodel.MediaDetailViewModel
import com.dhhxfggg.pjm.ui.viewmodel.MediaLoadError
import java.io.File

/** 查看器日志 tag */
internal const val TAG_MEDIA_VIEWER = "MediaDetail"

/**
 * 查看器当前该画什么。
 *
 * 它同时是那段入场动画的目标态：从「加载中」切到任何一种真实内容时做一次
 * 淡入 + 轻微放大。**这就是「点开文件」的动画**：
 * 路由层的转场只有 240ms 且目标帧往往还是一张空底，光靠它看起来就是硬切；
 * 内容真正就绪时再浮现一次，用户才觉得「文件是被打开的」。
 */
private enum class ViewerKind {
    Loading,
    Image,
    Video,
    Audio,
    Text,
    Pdf,
    Apk,
    Archive,
    Unsupported,
}

/**
 * 播放失败的**类型化原因**：ViewModel / 界面状态只持有它，文案在渲染处按当前语言取。
 *
 * 直接甩 `PlaybackException` 的 message 没有意义（大多是 `ERROR_CODE_DECODING_FAILED`
 * 这种开发者措辞）。这里按错误类型分成「换应用能解决」与「文件本身有问题」两类，
 * 用户才知道下一步该做什么；未知错误保留技术错误码名，方便反馈问题时对照日志。
 */
internal sealed interface PlaybackFailure {
    /** 解码/解复用失败：多数是手机没有对应的硬解码器（例如某些 RMVB / 冷门编码） */
    data object CodecUnsupported : PlaybackFailure

    /** 容器/文件损坏或截断：换应用也播不了，要用户重新获取文件 */
    data object FileCorrupt : PlaybackFailure

    /** 网络读取失败（连接失败或超时） */
    data object Network : PlaybackFailure

    /** 音频输出被其它应用抢占（通话、其它播放器） */
    data object AudioOutputOccupied : PlaybackFailure

    /** 未归入以上分组的错误：原样显示技术错误码名（不翻译） */
    data class Unknown(
        val codeName: String,
    ) : PlaybackFailure
}

/** 纯分组逻辑：只看 Media3 的错误码，不依赖播放器实例。 */
internal fun playbackFailureOf(
    errorCode: Int,
    errorCodeName: String,
): PlaybackFailure =
    when (errorCode) {
        // 解码/解复用失败：多数是手机没有对应的硬解码器（例如某些 RMVB / 冷门编码）
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
        -> PlaybackFailure.CodecUnsupported

        // 容器/文件损坏或截断：换应用也播不了，要用户重新获取文件
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
        PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
        PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        -> PlaybackFailure.FileCorrupt

        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        -> PlaybackFailure.Network

        PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
        PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED,
        -> PlaybackFailure.AudioOutputOccupied

        else -> PlaybackFailure.Unknown(errorCodeName)
    }

/** 播放器回调的桥接：从 [PlaybackException] 取出错误码与名称交给 [playbackFailureOf]。 */
internal fun describePlaybackError(error: PlaybackException): PlaybackFailure = playbackFailureOf(error.errorCode, error.errorCodeName)

/** [PlaybackFailure] → 字符串资源 id；未知错误没有资源（界面原样显示技术 codeName），返回 null。 */
@StringRes
internal fun playbackFailureMessageRes(failure: PlaybackFailure): Int? =
    when (failure) {
        PlaybackFailure.CodecUnsupported -> R.string.playback_error_codec_unsupported
        PlaybackFailure.FileCorrupt -> R.string.playback_error_file_corrupt
        PlaybackFailure.Network -> R.string.playback_error_network
        PlaybackFailure.AudioOutputOccupied -> R.string.playback_error_audio_output_occupied
        is PlaybackFailure.Unknown -> null
    }

/** 把 [PlaybackFailure] 映射为当前语言的用户文案（未知错误直接显示技术 codeName）。 */
@Composable
internal fun playbackFailureText(failure: PlaybackFailure): String {
    val resId = playbackFailureMessageRes(failure) ?: return (failure as PlaybackFailure.Unknown).codeName
    return stringResource(resId)
}

/** [MediaLoadError] → 字符串资源 id（缺失的路径作为 `%1$s` 参数传入）。 */
@StringRes
internal fun mediaLoadErrorRes(error: MediaLoadError): Int =
    when (error) {
        is MediaLoadError.Missing -> R.string.media_load_missing_path
    }

/** 媒体详情加载失败的原因文案（[MediaLoadError] 的唯一映射处）。 */
@Composable
internal fun mediaLoadErrorText(error: MediaLoadError): String =
    when (error) {
        is MediaLoadError.Missing -> stringResource(mediaLoadErrorRes(error), error.relativePath)
    }

/**
 * 统一的文件查看器：图片 / 视频 / 音频 / 文本。
 *
 * 设计目标（按使用反馈走）：
 * 1. 手势一致：缩放、平移、亮度音量、拖动进度共用同一套坐标，各页不再各写一套；
 * 2. 渲染都在应用内完成，不把文件甩给系统应用（确实不支持的类型除外）；
 * 3. 图片按屏幕需要的尺寸解码，避免一次性读入原图导致卡顿与 OOM。
 *
 * 不支持的类型只给一句说明加一个「用系统应用打开」入口，不假装能预览。
 */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun MediaDetailScreen(
    relativePath: String,
    onBack: () -> Unit,
    viewModel: MediaDetailViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val fileEntity by viewModel.fileEntity.collectAsStateWithLifecycle()
    val categoryFiles by viewModel.categoryFiles.collectAsStateWithLifecycle()
    // 索引里查不到这条记录时 ViewModel 会写这条错误。
    // **必须收**：不收的话界面会永远停在「加载中」的转圈上 ——
    // 用户点开一个已被删除的文件，看到的是一台永不停的加载器，而不是「它不在了」。
    val loadError by viewModel.loadError.collectAsStateWithLifecycle()
    val iconPack = rememberIconPack()

    LaunchedEffect(relativePath) {
        viewModel.loadFile(relativePath)
    }

    val entity = fileEntity
    val file =
        remember(entity) {
            entity?.let { CabinetManager.getFileFromEntity(context, it) }
        }

    // 查看器跟随**应用当前主题**，不再无条件切成深色。
    //
    // 以前的写法是把整个子树换成深色配色 + 纯黑底，理由是「黑底之上用浅色主题的色槽
    // 对比度不够」。但那等于强行把查看器变成另一个应用：用户在浅色主题下打开一张图，
    // 突然进了全黑界面，返回又跳回浅色 —— 观感上就是「硬塞进来的一个页面」。
    //
    // 现在改成：底色按主题给（浅色主题用 surface，深色主题用近黑），
    // 配色用应用自己的色槽。下面这些查看器本来就都走「配对色槽」而不是写死颜色，
    // 所以浅色下同样成立。
    val scheme = MaterialTheme.colorScheme
    val isDark = scheme.surface.luminance() < 0.5f
    val viewerBackground = if (isDark) Color.Black else scheme.surface

    val kind =
        when {
            entity == null || file == null -> ViewerKind.Loading
            // 图片列表没加载完就先别建 pager：否则初始页固定在第 0 张，
            // 点开任何图都会显示错的那张。这段时间仍算「加载中」。
            entity.isImage && categoryFiles.isEmpty() -> ViewerKind.Loading
            entity.isImage -> ViewerKind.Image
            FileUtils.isVideoFile(entity.name) -> ViewerKind.Video
            FileUtils.isAudioFile(entity.name) -> ViewerKind.Audio
            FileUtils.isTextFile(entity.name) -> ViewerKind.Text
            FileUtils.isPdfFile(entity.name) -> ViewerKind.Pdf
            FileUtils.isApkFile(entity.name) -> ViewerKind.Apk
            isBrowsableArchive(entity.name) -> ViewerKind.Archive
            else -> ViewerKind.Unsupported
        }

    Box(modifier = Modifier.fillMaxSize().background(viewerBackground)) {
        AnimatedContent(
            targetState = kind,
            // 内容浮现：淡入 + 从 0.97 放大到原尺寸。退场比进场快，让「退」更干脆。
            // 复用 PjmMotion 的时长（220ms），与页面转场、提示条保持同一套节奏。
            transitionSpec = {
                (fadeIn(PjmMotion.enter<Float>()) + scaleIn(initialScale = 0.97f, animationSpec = PjmMotion.enter())) togetherWith
                    fadeOut(tween(PjmMotion.EXIT_MS))
            },
            label = "viewer",
        ) { target ->
            if (target == ViewerKind.Loading) {
                val error = loadError
                when {
                    // 查不到这条记录：不要再转圈，直接说清楚它不在了
                    error != null ->
                        Box(
                            modifier = Modifier.fillMaxSize().padding(horizontal = PjmSpacing.Panel),
                            contentAlignment = Alignment.Center,
                        ) {
                            PjmEmptyState(
                                icon = iconPack.stateWarning,
                                title = stringResource(R.string.media_open_failed),
                                description = mediaLoadErrorText(error),
                                actionLabel = stringResource(R.string.action_back),
                                onAction = onBack,
                            )
                        }
                    // 图片的加载态与其它类型不同：图片在等整份分类列表，文案与观感都要区分
                    entity?.isImage == true -> ImageListLoading()
                    else -> LoadingHint()
                }
            } else {
                val current = entity
                val currentFile = file
                if (current == null || currentFile == null) {
                    // 内容态却拿不到文件：退回加载态而不是崩（例如刚好被删除）
                    LoadingHint()
                } else {
                    ViewerContent(
                        kind = target,
                        entity = current,
                        file = currentFile,
                        categoryFiles = categoryFiles,
                        onBack = onBack,
                        viewModel = viewModel,
                    )
                }
            }
        }
    }
}

/**
 * 各类查看器的实际内容。
 *
 * 抽出来只为让 [MediaDetailScreen] 的 AnimatedContent 目标态保持清晰：
 * 入场动画按 [ViewerKind] 切换，内容本身不需要知道动画的存在。
 */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun ViewerContent(
    kind: ViewerKind,
    entity: FileEntity,
    file: File,
    categoryFiles: List<FileEntity>,
    onBack: () -> Unit,
    viewModel: MediaDetailViewModel,
) {
    when (kind) {
        ViewerKind.Loading -> Unit
        ViewerKind.Image -> {
            // 列表里没有当前这张时退回「只看这一张」：clamp 到 0 会变成点 A 看 B
            val foundIndex = categoryFiles.indexOfFirst { it.relativePath == entity.relativePath }
            val startIndex =
                if (foundIndex < 0) {
                    PjmLogger.w(TAG_MEDIA_VIEWER, "image not in category list, fallback to single: " + entity.relativePath)
                    0
                } else {
                    foundIndex
                }
            ImagePager(
                files = if (foundIndex < 0) listOf(entity) else categoryFiles,
                startIndex = startIndex,
                onBack = onBack,
            )
        }
        ViewerKind.Video -> {
            // remember：整个视频列表的过滤只在 categoryFiles 变化时做一次。
            // 放在组合体里会让每次重组（进度更新、控制条显隐）都把整份分类列表重扫一遍。
            val videos =
                if (categoryFiles.isEmpty()) {
                    listOf(entity)
                } else {
                    remember(categoryFiles) { categoryFiles.filter { FileUtils.isVideoFile(it.name) } }
                }
            // 列表里没有当前这条时退回「只播这一条」：clamp 到 0 会变成点 A 播 B
            val foundIndex = videos.indexOfFirst { it.relativePath == entity.relativePath }
            val startIndex =
                if (foundIndex < 0) {
                    PjmLogger.w(TAG_MEDIA_VIEWER, "video not in category list, fallback to single: " + entity.relativePath)
                    0
                } else {
                    foundIndex
                }
            VideoPager(
                files = if (foundIndex < 0) listOf(entity) else videos,
                startIndex = startIndex,
                onBack = onBack,
            )
        }
        ViewerKind.Audio -> {
            val audios =
                if (categoryFiles.isEmpty()) {
                    listOf(entity)
                } else {
                    remember(categoryFiles) { categoryFiles.filter { FileUtils.isAudioFile(it.name) } }
                }
            // 队列里没有当前这首时退回「只播这一首」：clamp 到 0 会变成点这首放那首
            val foundIndex = audios.indexOfFirst { it.relativePath == entity.relativePath }
            val startIndex =
                if (foundIndex < 0) {
                    PjmLogger.w(TAG_MEDIA_VIEWER, "audio not in category list, fallback to single: " + entity.relativePath)
                    0
                } else {
                    foundIndex
                }
            AudioViewer(
                file = file,
                title = FileUtils.normalizedDisplayName(entity),
                queue = if (foundIndex < 0) listOf(entity) else audios,
                startIndex = startIndex,
                onBack = onBack,
            )
        }
        ViewerKind.Text ->
            ReaderScreen(
                file = file,
                title = FileUtils.normalizedDisplayName(entity),
                onBack = onBack,
            )
        // PDF：按页渲染的独立查看器。它不能走文本阅读器（二进制格式），
        // 也不交给系统应用 —— 应用内能读就不必跳出。
        ViewerKind.Pdf ->
            PdfViewerScreen(
                file = file,
                title = FileUtils.normalizedDisplayName(entity),
                onBack = onBack,
            )
        // APK：解析清单展示包名/版本/权限/签名，安装入口交给系统安装器
        ViewerKind.Apk ->
            ApkInfoScreen(
                file = file,
                title = FileUtils.normalizedDisplayName(entity),
                onBack = onBack,
            )
        // 压缩包：应用内列目录，图片与文本可直接预览（音视频等给出解压出路）
        ViewerKind.Archive ->
            ArchiveBrowserScreen(
                archive = file,
                title = FileUtils.normalizedDisplayName(entity),
                onBack = onBack,
                onExtractToCabinet = { pwd, onNeedPassword ->
                    viewModel.extractArchiveToCabinet(entity, pwd, onNeedPassword)
                },
                onExtractEntryToCabinet = { path, ordinal, pwd, onNeedPassword ->
                    viewModel.extractArchiveEntryToCabinet(entity, path, ordinal, pwd, onNeedPassword)
                },
            )
        ViewerKind.Unsupported -> UnsupportedViewer(file = file, onBack = onBack)
    }
}

@Composable
private fun ImageListLoading() {
    // 底色不写死黑色：浅色主题下这里是浅底，写死黑会闪一下黑屏
    Box(
        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface),
        contentAlignment = Alignment.Center,
    ) {
        PjmCircularProgress(color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun LoadingHint() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        // 失败态只由 ViewModel 的 loadError 驱动（见上面的 Loading 分支）。
        // 不能用一个和真实加载无关的计时器来「猜」失败：慢设备解码大文件
        // 超过 2.5 秒就会误报「加载失败」，而文件其实马上就绪。
        PjmCircularProgress(color = MaterialTheme.colorScheme.primary)
    }
}
