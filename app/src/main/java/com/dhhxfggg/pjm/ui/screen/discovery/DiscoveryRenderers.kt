package com.dhhxfggg.pjm.ui.screen.discovery

import android.content.Context
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import coil3.compose.AsyncImage
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Pause
import com.composables.icons.lucide.Play
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.domain.util.CabinetPaths
import com.dhhxfggg.pjm.domain.util.DiscoveryPlayerPool
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.domain.util.ShareUtils
import com.dhhxfggg.pjm.ui.component.PjmIconButton
import com.dhhxfggg.pjm.ui.component.PlayerProgressBar
import com.dhhxfggg.pjm.ui.component.ZoomableCabinetImage
import com.dhhxfggg.pjm.ui.component.formatPlaybackTime
import com.dhhxfggg.pjm.ui.component.rememberAudioInfo
import com.dhhxfggg.pjm.ui.component.rememberIsAppVisible
import com.dhhxfggg.pjm.ui.component.rememberPlayerProgress
import com.dhhxfggg.pjm.ui.theme.IconPack
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.rememberIconPack
import com.dhhxfggg.pjm.ui.viewmodel.DiscoveryItem

/**
 * 发现页各类型的渲染器与配套小组件：图片、音频、条目分派。
 *
 * 视频渲染器因为带全屏/手势逻辑单独放在 `DiscoveryVideoRenderer.kt`。
 *
 * 渲染单个发现条目：按类型分派到图片、视频或音频。
 *
 * @param item 待渲染的条目
 * @param isActive 当前是否是该条目的激活页
 */
@Composable
internal fun DiscoveryItemRenderer(
    item: DiscoveryItem,
    isActive: Boolean,
    isScrolling: Boolean,
    isFullScreen: Boolean,
    bottomPadding: Dp,
    onToggleFullScreen: () -> Unit,
    onLockChange: (Boolean) -> Unit,
    onLongPress: () -> Unit,
    onVideoEnded: () -> Unit,
    onPlaybackBusyChange: ((Boolean) -> Unit)? = null,
    audioCoverPath: String? = null,
) {
    key(item.displayId) {
        when (item) {
            is DiscoveryItem.Image -> DiscoveryImageRenderer(item, onLockChange, onLongPress)
            is DiscoveryItem.Audio ->
                DiscoveryAudioRenderer(
                    item = item,
                    isActive = isActive,
                    isScrolling = isScrolling,
                    bottomPadding = bottomPadding,
                    onLongPress = onLongPress,
                    onAudioEnded = onVideoEnded,
                    fallbackCoverPath = audioCoverPath,
                    onPlaybackBusyChange = onPlaybackBusyChange,
                )
            is DiscoveryItem.Video ->
                DiscoveryVideoRenderer(
                    item,
                    isActive,
                    isScrolling,
                    isFullScreen,
                    bottomPadding,
                    onToggleFullScreen,
                    onLockChange,
                    onLongPress,
                    onVideoEnded,
                    onPlaybackBusyChange = onPlaybackBusyChange,
                )
        }
    }
}

/**
 * 图片类发现条目的渲染与手势。
 */
@Composable
internal fun DiscoveryImageRenderer(
    item: DiscoveryItem.Image,
    onLockChange: (Boolean) -> Unit,
    onLongPress: () -> Unit,
) {
    // 和库内查看器共用同一个缩放组件：边界由组件统一算，放大后不会把图拖出屏幕
    ZoomableCabinetImage(
        file = item.file,
        onZoomedChange = onLockChange,
        onLongPress = onLongPress,
    )
}

/**
 * 音频发现页：封面 + 标题/艺术家 + 官方 PlayerView 控制条。
 * 播放器仍从复用池借，切页即释放，和视频页一致；播完自动连播由 onAudioEnded 驱动。
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun DiscoveryAudioRenderer(
    item: DiscoveryItem.Audio,
    isActive: Boolean,
    isScrolling: Boolean,
    bottomPadding: Dp,
    onLongPress: () -> Unit,
    onAudioEnded: () -> Unit,
    fallbackCoverPath: String? = null,
    onPlaybackBusyChange: ((Boolean) -> Unit)? = null,
) {
    val context = LocalContext.current
    val iconPack = rememberIconPack()
    // 没有内嵌封面时用一张随机图片当封面（尺寸交给 Coil 采样，不会整张原图进内存）
    val fallbackCover = fallbackCoverPath?.let { remember(it) { CabinetPaths.getFileByRelativePath(context, it) } }
    var exoPlayer by remember { mutableStateOf<ExoPlayer?>(null) }
    val info = rememberAudioInfo(item.file)
    val isAppVisible = rememberIsAppVisible()

    DisposableEffect(item.displayId, isActive) {
        if (!isActive) {
            onDispose {}
        } else {
            val player = DiscoveryPlayerPool.acquire(context)
            exoPlayer = player
            val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", item.file)
            player.setMediaItem(MediaItem.fromUri(uri))
            player.prepare()
            val listener =
                object : Player.Listener {
                    override fun onPlaybackStateChanged(state: Int) {
                        // 缓冲开始/结束也算"忙"：播放中裁剪窗口会打断正在用的解码器
                        onPlaybackBusyChange?.invoke(player.isPlaybackBusy())
                        if (state == Player.STATE_ENDED) onAudioEnded()
                    }

                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        onPlaybackBusyChange?.invoke(player.isPlaybackBusy())
                    }
                }
            player.addListener(listener)
            // 监听器在 prepare() 之后才挂上，先主动上报一次当前状态
            onPlaybackBusyChange?.invoke(player.isPlaybackBusy())
            onDispose {
                player.removeListener(listener)
                DiscoveryPlayerPool.release(player)
                exoPlayer = null
                onPlaybackBusyChange?.invoke(false)
            }
        }
    }

    LaunchedEffect(isActive, isScrolling, isAppVisible) {
        val player = exoPlayer ?: return@LaunchedEffect
        if (isActive && !isScrolling && isAppVisible) {
            // 与视频渲染器同一条恢复路径：内存压力会把在用实例 stop 到 IDLE，
            // 只 play() 不会重新缓冲，音频会「切后台回来就不响了」。
            if (DiscoveryPlayerPool.needsReprepare(player)) player.prepare()
            player.play()
        } else {
            player.pause()
        }
    }

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(Color.Black)
                .padding(bottom = bottomPadding)
                .pointerInput(item.displayId) {
                    detectTapGestures(onLongPress = { onLongPress() })
                },
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = PjmSpacing.ScreenGutter, vertical = 72.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.weight(0.5f))
            val artwork = info?.artwork
            if (artwork != null) {
                Image(
                    bitmap = artwork.asImageBitmap(),
                    contentDescription = null,
                    modifier =
                        Modifier
                            .fillMaxWidth(0.72f)
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(20.dp)),
                    contentScale = ContentScale.Crop,
                )
            } else if (fallbackCover != null) {
                // 兜底封面来自「随机取一张图片」，那张图随时可能被用户删掉。
                // 加载失败时必须回落到**音符图标**，而不是一块 6% 白的空方块 ——
                // 后者和「没有封面」几乎一样难看出区别，用户只会觉得界面坏了。
                var coverFailed by remember(fallbackCover) { mutableStateOf(false) }
                Box(
                    modifier = Modifier.fillMaxWidth(0.72f).aspectRatio(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    if (coverFailed) {
                        AudioCoverPlaceholder(iconPack = iconPack)
                    } else {
                        AsyncImage(
                            model = fallbackCover,
                            contentDescription = null,
                            modifier =
                                Modifier
                                    .fillMaxSize()
                                    .clip(RoundedCornerShape(20.dp)),
                            contentScale = ContentScale.Crop,
                            onError = { coverFailed = true },
                            onSuccess = { coverFailed = false },
                        )
                    }
                }
            } else {
                AudioCoverPlaceholder(iconPack = iconPack)
            }
            Spacer(Modifier.height(PjmSpacing.Panel))
            Text(
                text = info?.title ?: FileUtils.normalizedDisplayName(item.entity),
                color = Color.White,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(PjmSpacing.Tight))
            Text(
                text =
                    listOfNotNull(info?.artist, info?.album)
                        .filter { it.isNotBlank() }
                        .joinToString(" · ")
                        .ifBlank { stringResource(R.string.label_unknown_artist) },
                color = Color.White.copy(alpha = 0.6f),
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.weight(0.4f))
            DiscoveryAudioControls(player = exoPlayer)
        }
    }
}

/**
 * 音频播放控制条：进度、时间与播放/暂停。
 * 自行绘制而不用 PlayerView，避免在封面上再叠一层画面。
 */
@Composable
private fun DiscoveryAudioControls(player: ExoPlayer?) {
    // 轮询/拖动锁定逻辑和视频页共用一份，这里只管排布
    val progress = rememberPlayerProgress(player)
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.Small)) {
        PlayerProgressBar(
            progress = progress.fraction,
            onScrub = { fraction -> progress.scrubTo((fraction * progress.durationMs).toLong()) },
            onSeek = {
                val target = (it * progress.durationMs).toLong()
                player?.seekTo(target)
                progress.endScrub(target)
            },
            activeColor = Color.White,
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.Small),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(formatPlaybackTime(progress.shownPositionMs), color = Color.White.copy(alpha = 0.7f), fontSize = 11.sp)
            Text(formatPlaybackTime(progress.durationMs), color = Color.White.copy(alpha = 0.7f), fontSize = 11.sp)
        }
        Column(
            modifier = Modifier.align(Alignment.CenterHorizontally),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // 纯图标按钮走统一档位；播放器的命中区比工具栏大，用 containerSize 指定。
            PjmIconButton(
                icon = if (progress.isPlaying) Lucide.Pause else Lucide.Play,
                contentDescription = stringResource(if (progress.isPlaying) R.string.action_pause else R.string.action_play),
                onClick = { if (progress.isPlaying) player?.pause() else player?.play() },
                tint = Color.White,
                iconSize = 44.dp,
                containerSize = 64.dp,
            )
        }
    }
}

/**
 * 通过系统分享当前发现条目。
 *
 * 统一走 [ShareUtils]：MIME 由真实文件类型推导，并写入 ClipData 保证读权限随 Intent 授予。
 */
internal fun shareDiscoveryItem(
    context: Context,
    item: DiscoveryItem,
    chooserTitle: String,
) {
    // 三种媒体各自对应一个 MIME 大类：音频落进 video/* 时，
    // 系统分享面板只列视频应用，接收方也按 video/* 过滤 —— 分享音乐基本失败（#214）。
    val mimeType =
        when (item) {
            is DiscoveryItem.Image -> "image/*"
            is DiscoveryItem.Audio -> "audio/*"
            is DiscoveryItem.Video -> "video/*"
        }
    val chooser = ShareUtils.createShareChooser(context, item.file, chooserTitle, mimeType)
    if (chooser == null) {
        AppNoticeBus.warning(title = context.getString(R.string.toast_share_nothing_available))
        return
    }
    runCatching { context.startActivity(chooser) }
        .onFailure { AppNoticeBus.warning(title = context.getString(R.string.toast_share_nothing_available)) }
}

/**
 * 播放器是否正在播放或缓冲。发现页据此决定能否裁剪浏览队列窗口 —— 播放中不动列表。
 */
internal fun ExoPlayer.isPlaybackBusy(): Boolean = playWhenReady && (isPlaying || playbackState == Player.STATE_BUFFERING)

/** 音频没有内嵌封面时的占位：居中音符图标 + 淡背景 */
@Composable
private fun AudioCoverPlaceholder(iconPack: IconPack) {
    Box(
        modifier =
            Modifier
                .fillMaxWidth(0.72f)
                .aspectRatio(1f)
                .clip(RoundedCornerShape(20.dp))
                .background(Color.White.copy(alpha = 0.06f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = iconPack.fileAudio,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.7f),
            modifier = Modifier.size(96.dp),
        )
    }
}
