package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import com.composables.icons.lucide.*
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.ui.component.PjmCircularProgress
import com.dhhxfggg.pjm.ui.screen.viewer.ApkInfoScreen
import com.dhhxfggg.pjm.ui.screen.viewer.ArchiveBrowserScreen
import com.dhhxfggg.pjm.ui.screen.viewer.PdfViewerScreen
import com.dhhxfggg.pjm.ui.screen.viewer.isBrowsableArchive
import com.dhhxfggg.pjm.ui.theme.DarkColorScheme
import com.dhhxfggg.pjm.ui.viewmodel.MediaDetailViewModel
import kotlinx.coroutines.delay

/** 查看器日志 tag */
internal const val TAG_MEDIA_VIEWER = "MediaDetail"

/**
 * 把播放器错误翻译成用户能看懂、且**能据此行动**的一句话。
 *
 * 直接甩 `PlaybackException` 的 message 没有意义（大多是 `ERROR_CODE_DECODING_FAILED`
 * 这种开发者措辞）。这里按错误类型分成「换应用能解决」与「文件本身有问题」两类，
 * 用户才知道下一步该做什么。
 */
internal fun describePlaybackError(error: PlaybackException): String =
    when (error.errorCode) {
        // 解码/解复用失败：多数是手机没有对应的硬解码器（例如某些 RMVB / 冷门编码）
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
        -> "这个编码当前设备无法解码，可以用系统播放器或其它应用试试"

        // 容器/文件损坏或截断：换应用也播不了，要用户重新获取文件
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
        PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
        PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        -> "文件读取失败或已损坏，请确认文件是否完整"

        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        -> "网络读取失败"

        // 音频输出被其它应用抢占（通话、其它播放器）
        PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
        PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED,
        -> "音频输出启动失败，可能被其它应用占用"

        else -> error.errorCodeName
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

    LaunchedEffect(relativePath) {
        viewModel.loadFile(relativePath)
    }

    val entity = fileEntity
    val file =
        remember(entity) {
            entity?.let { CabinetManager.getFileFromEntity(context, it) }
        }

    // 查看器整块铺**纯黑**（图片/视频/音频都需要中性底，不然画面被染上主题色）。
    //
    // ### 为什么必须把配色也切成深色
    // 黑底之上如果继续用浅色主题的色槽，`primary` 是 #0074BE、`error` 是 #BA1A1A、
    // `onSurfaceVariant` 是 #546E7E —— 三个都是深色，压在纯黑上分别只有
    // 4.24:1 / 3.25:1 / 3.91:1，而它们正被用来画歌词高亮、播放模式图标、
    // 播放列表序号。表现就是「按钮和文字跟背景一样黑，看着很奇怪」。
    //
    // 这里把子树整个切到深色配色：同一批调用点不改一行，`primary` 变成 #74C6FF
    // （11.26:1）、`error` 变成 #FFB4AB（12.37:1），压在黑上全部达标。
    // 组件代码里本来就该用「配对色槽」而不是写死颜色 —— 这条约束在这里才真正成立。
    MaterialTheme(colorScheme = DarkColorScheme) {
        Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
            when {
                entity == null || file == null -> LoadingHint()
                entity.isImage -> {
                    // 列表没加载完就先别建 pager：否则初始页固定在第 0 张，点开任何图都会显示错的那张
                    if (categoryFiles.isEmpty()) {
                        ImageListLoading()
                    } else {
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
                }
                FileUtils.isVideoFile(entity.name) -> {
                    // remember：整个音频或视频列表的过滤只在 categoryFiles 变化时做一次。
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
                FileUtils.isAudioFile(entity.name) -> {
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
                FileUtils.isTextFile(entity.name) ->
                    ReaderScreen(
                        file = file,
                        title = FileUtils.normalizedDisplayName(entity),
                        onBack = onBack,
                    )
                // PDF：按页渲染的独立查看器。它不能走文本阅读器（二进制格式），
                // 也不交给系统应用 —— 应用内能读就不必跳出。
                FileUtils.isPdfFile(entity.name) ->
                    PdfViewerScreen(
                        file = file,
                        title = FileUtils.normalizedDisplayName(entity),
                        onBack = onBack,
                    )
                // APK：解析清单展示包名/版本/权限/签名，安装入口交给系统安装器
                FileUtils.isApkFile(entity.name) ->
                    ApkInfoScreen(
                        file = file,
                        title = FileUtils.normalizedDisplayName(entity),
                        onBack = onBack,
                    )
                // 压缩包：应用内列目录，图片与文本可直接预览（音视频等给出解压出路）
                isBrowsableArchive(entity.name) ->
                    ArchiveBrowserScreen(
                        archive = file,
                        title = FileUtils.normalizedDisplayName(entity),
                        onBack = onBack,
                    )
                else -> UnsupportedViewer(file = file, onBack = onBack)
            }
        }
    }
}

@Composable
private fun ImageListLoading() {
    Box(modifier = Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        PjmCircularProgress(color = Color.White)
    }
}

@Composable
private fun LoadingHint() {
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(2500)
        failed = true
    }
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (failed) {
            Text(stringResource(R.string.error_media_load_failed), color = Color.White)
        } else {
            PjmCircularProgress(color = Color.White)
        }
    }
}
