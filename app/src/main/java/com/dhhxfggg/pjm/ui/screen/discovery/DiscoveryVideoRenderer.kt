package com.dhhxfggg.pjm.ui.screen.discovery

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Play
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.util.DiscoveryPlayerPool
import com.dhhxfggg.pjm.ui.component.PjmIconButton
import com.dhhxfggg.pjm.ui.component.VideoControlBar
import com.dhhxfggg.pjm.ui.component.VideoSurface
import com.dhhxfggg.pjm.ui.component.rememberIsAppVisible
import com.dhhxfggg.pjm.ui.component.rememberPlayerProgress
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.viewmodel.DiscoveryItem

/**
 * 视频类发现条目的渲染与播放控制。
 *
 * 本文件只做搬移：全屏切换、手势（单击/双击/长按/横向拖动）与播放器生命周期
 * 与拆分前完全一致，没有改动任何逻辑。
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun DiscoveryVideoRenderer(
    item: DiscoveryItem.Video,
    isActive: Boolean,
    isScrolling: Boolean,
    isFullScreen: Boolean,
    bottomPadding: Dp,
    onToggleFullScreen: () -> Unit,
    onLockChange: (Boolean) -> Unit,
    onLongPress: () -> Unit,
    onVideoEnded: () -> Unit,
    onPlaybackBusyChange: ((Boolean) -> Unit)? = null,
) {
    val context = LocalContext.current
    // 手势回调不是组合作用域，用 LocalResources（跟随语言/配置变化）而不是 LocalContext 读资源
    val resources = LocalResources.current
    // 从复用池借播放器，避免滑动时反复创建与销毁 MediaCodec 实例
    var exoPlayer by remember { mutableStateOf<ExoPlayer?>(null) }

    // 进度、时长与播放状态统一交给共享状态轮询，本层不再自己缓存 duration：
    // 父层与子组件各存一份时，两边的值在切集后会短暂不一致。
    // 注意：本层只在手势回调里读它（手势回调不属于重组作用域，读它不会引起重组）。
    val progress = rememberPlayerProgress(exoPlayer)
    var showControls by remember { mutableStateOf(false) }
    var seekLabel by remember { mutableStateOf("") }

    // 只有激活项借用播放器，非激活项归还，避免多实例并存争抢音频焦点
    DisposableEffect(item.displayId, isActive) {
        if (!isActive) {
            onDispose {}
        } else {
            val player = DiscoveryPlayerPool.acquire(context)
            exoPlayer = player
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", item.file)
            player.setMediaItem(MediaItem.fromUri(uri))
            player.prepare()
            val listener =
                object : Player.Listener {
                    override fun onPlaybackStateChanged(s: Int) {
                        // 缓冲开始/结束也算"忙"：播放中裁剪窗口会打断正在用的解码器
                        onPlaybackBusyChange?.invoke(player.isPlaybackBusy())
                        // 播完自动连播下一项（发现页两种视频模式共用）
                        if (s == Player.STATE_ENDED) onVideoEnded()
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

    // 播放条件必须并入「App 是否在前台」：只看 isActive 与 isScrolling 时，
    // 按 Home 键或熄屏后这些条件依然成立，视频音频会继续播放（耗电，隐私场景也很尴尬）。
    val isAppVisible = rememberIsAppVisible()
    LaunchedEffect(isActive, isScrolling, isAppVisible) {
        val player = exoPlayer ?: return@LaunchedEffect
        if (isActive && !isScrolling && isAppVisible) {
            // 内存压力回调会把在用播放器 stop 到 IDLE（见 DiscoveryPlayerPool.trimMemory）。
            // 此时直接 play() 不会重新缓冲，画面会永久黑屏 —— 必须先 prepare()。
            // 判定按实例（读自身的 playbackState），多个渲染器互不影响。
            if (DiscoveryPlayerPool.needsReprepare(player)) player.prepare()
            player.play()
        } else {
            player.pause()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        VideoSurface(
            player = exoPlayer,
            modifier = Modifier.fillMaxSize(),
        )

        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(Color.Transparent)
                    .pointerInput(item.displayId) {
                        detectTapGestures(
                            onTap = { showControls = !showControls },
                            onDoubleTap = { offset ->
                                // 左右分区跳转：左 1/3 后退、右 1/3 前进、中间不动作
                                val w = size.width.toFloat()
                                val pos = exoPlayer?.currentPosition ?: 0L
                                val total = progress.durationMs
                                val target =
                                    when {
                                        total <= 15_000L -> pos
                                        offset.x < w / 3f -> (pos - 10_000L).coerceAtLeast(0L)
                                        offset.x > w * 2f / 3f -> (pos + 10_000L).coerceAtMost(total)
                                        else -> pos
                                    }
                                if (target != pos) exoPlayer?.seekTo(target)
                            },
                            onLongPress = { onLongPress() },
                        )
                    }.pointerInput(item.displayId) {
                        var dragTotalX = 0f
                        var startPosition = 0L
                        // 松手要对齐到这个位置；拖到哪就算哪（取消也一样）
                        var lastPosition = 0L
                        // 边拖边 seek 要节流（和查看器同一套 80ms）：每帧 seek 会不停打断解码器
                        var lastScrubSeekAt = 0L
                        // 提示文案只在「差几秒」变化时重建，避免每帧都 getString 并写 state
                        var lastShownDiffSec = Long.MIN_VALUE
                        detectHorizontalDragGestures(
                            onDragStart = {
                                onLockChange(true)
                                // 拖动进度时不弹控制条：只显示中间的秒数提示
                                dragTotalX = 0f
                                startPosition = exoPlayer?.currentPosition ?: 0L
                                lastPosition = startPosition
                                lastShownDiffSec = Long.MIN_VALUE
                                progress.scrubTo(startPosition)
                            },
                            onDragEnd = {
                                onLockChange(false)
                                seekLabel = ""
                                // 节流可能没跟上最后一小段：松手补齐到最终位置
                                exoPlayer?.seekTo(lastPosition)
                                progress.endScrub(lastPosition)
                            },
                            onDragCancel = {
                                onLockChange(false)
                                seekLabel = ""
                                exoPlayer?.seekTo(lastPosition)
                                progress.endScrub(lastPosition)
                            },
                            onHorizontalDrag = { change, dragAmount ->
                                val total = progress.durationMs
                                // 总时长还没就绪（未 READY / 时长未知）：这次拖动不处理，
                                // 否则 coerceIn(0, 0) 会把进度直接拖回开头
                                if (total <= 0L) return@detectHorizontalDragGestures
                                dragTotalX += dragAmount
                                val screenWidth = size.width.toFloat()
                                val seekRatio = (dragTotalX / screenWidth) * 0.5f
                                val seekOffsetMs = (total * seekRatio).toLong()
                                val targetPosition = (startPosition + seekOffsetMs).coerceIn(0L, total)

                                lastPosition = targetPosition
                                progress.scrubTo(targetPosition)
                                val now = System.currentTimeMillis()
                                if (now - lastScrubSeekAt > 80L) {
                                    lastScrubSeekAt = now
                                    exoPlayer?.seekTo(targetPosition)
                                }

                                val diffSec = (targetPosition - startPosition) / 1000
                                if (diffSec != lastShownDiffSec) {
                                    lastShownDiffSec = diffSec
                                    seekLabel =
                                        if (diffSec >= 0) {
                                            resources.getString(R.string.fast_seek_forward, diffSec)
                                        } else {
                                            resources.getString(R.string.fast_seek_backward, diffSec)
                                        }
                                }

                                change.consume()
                            },
                        )
                    },
        )

        if (seekLabel.isNotEmpty()) {
            Surface(
                modifier =
                    Modifier
                        .align(Alignment.Center)
                        .padding(bottom = 60.dp),
                color = Color.Black.copy(alpha = 0.6f),
                shape = RoundedCornerShape(8.dp),
            ) {
                Text(seekLabel, color = Color.White, modifier = Modifier.padding(PjmSpacing.ScreenGutter), fontWeight = FontWeight.Bold)
            }
        }

        if (showControls && !progress.isPlaying) {
            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // 视频中央的播放键：容器与图标都放大到 80dp。
                PjmIconButton(
                    icon = Lucide.Play,
                    contentDescription = stringResource(R.string.action_play),
                    onClick = { exoPlayer?.play() },
                    tint = Color.White.copy(alpha = 0.8f),
                    iconSize = 80.dp,
                    containerSize = 80.dp,
                )
            }
        }

        // 控制条和查看器共用一份：进度更新只重组它自己，不波及播放器本体与手势层
        AnimatedVisibility(
            visible = showControls,
            enter = fadeIn() + slideInVertically { it },
            exit = fadeOut() + slideOutVertically { it },
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            VideoControlBar(
                player = exoPlayer,
                progress = progress,
                bottomPadding = bottomPadding + (if (isFullScreen) 16.dp else 48.dp),
                fullscreen = isFullScreen,
                onToggleFullscreen = onToggleFullScreen,
            )
        }
    }
}
