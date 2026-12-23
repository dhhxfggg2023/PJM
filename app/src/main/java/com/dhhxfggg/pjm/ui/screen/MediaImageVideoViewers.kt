package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.composables.icons.lucide.*
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.DiscoveryPlayerPool
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.domain.util.PlaybackPositionStore
import com.dhhxfggg.pjm.ui.component.PjmIconButton
import com.dhhxfggg.pjm.ui.component.VideoControlBar
import com.dhhxfggg.pjm.ui.component.VideoSurface
import com.dhhxfggg.pjm.ui.component.ZoomableCabinetImage
import com.dhhxfggg.pjm.ui.component.rememberIsAppVisible
import com.dhhxfggg.pjm.ui.component.rememberPlayerProgress
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.PjmIconSize
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

// 图片与视频查看器。
//
// 两者都按纵向 pager 组织：上滑下一项、下滑上一项，顺序与库里一致。
// 图片的缩放/平移交给共用组件，视频播放器从复用池借还，
// 所以这里只负责「当前是第几项」与页面标题。

/**
 * 图片查看：纵向 pager（上滑下一张、下滑上一张，按库里的顺序连续看）。
 *
 * 缩放/平移交给开源库 me.saket.telephoto:zoomable：双指缩放、双击缩放、惯性滑动、
 * 边界回弹以及与 pager 的嵌套滚动（放大时拖图、缩到 1x 才翻页）都由它处理。
 */
@Composable
internal fun ImagePager(
    files: List<FileEntity>,
    startIndex: Int,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val pagerState =
        rememberPagerState(
            initialPage = startIndex.coerceIn(0, (files.size - 1).coerceAtLeast(0)),
        ) { files.size }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        VerticalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
            beyondViewportPageCount = 1,
        ) { page ->
            val entity = files.getOrNull(page) ?: return@VerticalPager
            val file = remember(entity.relativePath) { CabinetManager.getFileFromEntity(context, entity) }
            ZoomableImagePage(file)
        }
        val currentTitle =
            files
                .getOrNull(pagerState.currentPage)
                ?.let { FileUtils.normalizedDisplayName(it) }
                .orEmpty()
        ViewerTopBar(title = currentTitle, onBack = onBack, modifier = Modifier.align(Alignment.TopCenter))
    }
}

/**
 * 单张图片：直接用 Telephoto 官方的 ZoomableAsyncImage（Coil3 版）。
 *
 * 官方组件内部把 contentScale 与 contentLocation 统一交给 zoomableState，
 * 整张图始终完整可见，最大倍率按解码分辨率给出。若自己拿 `Modifier.zoomable` 配
 * `Image(contentScale = Fit)`，两侧各算各的内容边界，缩放与平移的边界会对不上，一拖就把画面顶出屏幕。
 */
@Composable
internal fun ZoomableImagePage(file: File) {
    // 缩放/边界/双击全部交给共用组件，库内查看器与发现页行为一致
    ZoomableCabinetImage(file = file, modifier = Modifier.fillMaxSize())
}

// ---------------- 视频 ----------------

/**
 * 视频查看：纵向 pager（上滑下一个、下滑上一个），页面内横向拖动拖进度。
 * 控制条只放播放/暂停 + 进度 + 时间，上下滑动交给 pager，互不抢手势。
 */
@Composable
internal fun VideoPager(
    files: List<FileEntity>,
    startIndex: Int,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val pagerState =
        rememberPagerState(
            initialPage = startIndex.coerceIn(0, (files.size - 1).coerceAtLeast(0)),
        ) { files.size }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        VerticalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
            beyondViewportPageCount = 0,
        ) { page ->
            val entity = files.getOrNull(page) ?: return@VerticalPager
            val file = remember(entity.relativePath) { CabinetManager.getFileFromEntity(context, entity) }
            VideoPage(
                file = file,
                relativePath = entity.relativePath,
                isActive = pagerState.settledPage == page,
            )
        }
        val title =
            files
                .getOrNull(pagerState.currentPage)
                ?.let { FileUtils.normalizedDisplayName(it) }
                .orEmpty()
        ViewerTopBar(title = title, onBack = onBack, modifier = Modifier.align(Alignment.TopCenter))
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun VideoPage(
    file: File,
    relativePath: String,
    isActive: Boolean,
) {
    val context = LocalContext.current
    // 文案在组合期取好（跟随语言/配置变化），双击手势回调里直接用
    val seekForward10Label = stringResource(R.string.video_seek_forward_10)
    val seekBack10Label = stringResource(R.string.video_seek_back_10)
    // 播放器从复用池借用，借与还必须在同一个 DisposableEffect 中配对：
    // 离开组合时 onDispose 一定归还并释放同一个实例，避免硬解器泄漏。
    var exoPlayer by remember(file.absolutePath) { mutableStateOf<ExoPlayer?>(null) }
    DisposableEffect(file.absolutePath) {
        val p =
            DiscoveryPlayerPool.acquire(context).apply {
                setMediaItem(MediaItem.fromUri(file.toURI().toString()))
                prepare()
                playWhenReady = false
            }
        // 续播：从上次离开的位置接着播。
        //
        // seek 放在 prepare 之后、起播之前：播放器复用了池里的实例，
        // 先 seek 再 prepare 的话，prepare 会把播放位置重置回 0。
        PlaybackPositionStore.positionOf(context, relativePath)?.let { resumeAt ->
            runCatching { p.seekTo(resumeAt) }
        }
        exoPlayer = p
        onDispose {
            // 离开时记下当前位置，下次从这儿继续。
            //
            // 只在「确实播过一段」时才有意义（positionOf 会忽略过短的位置）。
            runCatching {
                PlaybackPositionStore.save(
                    context = context,
                    relativePath = relativePath,
                    positionMs = p.currentPosition.coerceAtLeast(0L),
                    durationMs = p.duration.takeIf { it > 0L } ?: 0L,
                )
            }
            DiscoveryPlayerPool.release(p)
            exoPlayer = null
        }
    }
    val isAppVisible = rememberIsAppVisible()
    LaunchedEffect(exoPlayer, isActive, isAppVisible) {
        val p = exoPlayer ?: return@LaunchedEffect
        val shouldPlay = isActive && isAppVisible
        // 内存压力会把在用实例 stop 到 IDLE：此时 playWhenReady 不会触发重新缓冲，
        // 必须先 prepare()，否则详情页视频在切后台回来后永久黑屏。
        if (shouldPlay && DiscoveryPlayerPool.needsReprepare(p)) p.prepare()
        p.playWhenReady = shouldPlay
        if (!isActive) p.pause()
    }

    // 借到之前（首帧）和归还之后都只有外层黑底：手势层、控制条、双击跳转全都要一个非空的
    // 播放器实例，与其在十几处回调里各判一次空，不如在这里把「本页必须有播放器」写成前置条件。
    // 副作用在上面已经登记好了，这里提前返回不会漏掉 release。
    val player = exoPlayer ?: return

    // 进度、时长与播放状态和发现页共用同一份轮询。若在本层单独轮询并把位置写进本层状态，
    // 控制条一显示就会持续重组整页（含播放器 AndroidView）。
    val progress = rememberPlayerProgress(player)
    // 进入播放页不自动弹控制条：画面干净，需要时点一下再出现
    var showControls by remember { mutableStateOf(false) }
    var lastScrubSeekAt by remember { mutableLongStateOf(0L) }
    // 双击跳转的一次性提示（"+10s" / "-10s"），700ms 后自动消失
    var seekHint by remember { mutableStateOf<String?>(null) }
    // 播放失败原因（null = 正常）。
    //
    // 没有这个状态时，遇到不支持的编码/损坏文件用户只看到一片黑：
    // 播放器静默失败，控制条照常显示、时间不走，看起来像「卡住了」。
    // 实测这正是「某些格式打不开」最伤人的形态 —— 不知道发生了什么，也不知道能不能换别的应用打开。
    var playbackError by remember(file.absolutePath) { mutableStateOf<PlaybackFailure?>(null) }
    DisposableEffect(player, file.absolutePath) {
        val l =
            object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    playbackError = describePlaybackError(error)
                    PjmLogger.w(TAG_MEDIA_VIEWER, "视频播放失败: ${file.name} / ${error.errorCodeName}: ${error.message}")
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    // 恢复播放（换源、重试成功）后清掉错误提示
                    if (playbackState == Player.STATE_READY) playbackError = null
                }
            }
        player.addListener(l)
        onDispose { player.removeListener(l) }
    }

    // 长按 = 加速（整个画面统一）：按住 2x，按住的同时左右滑动调整倍速（0.5x~8x）。
    // 左半边不放「快速倒退」：横向拖动已经能做同样的事，再叠一个手势只会增加误触。
    var turboSpeed by remember { mutableFloatStateOf(0f) }
    var wasPlayingBeforeTurbo by remember { mutableStateOf(false) }
    val turboScope = rememberCoroutineScope()

    fun stopTurbo() {
        player.setPlaybackSpeed(1f)
        turboSpeed = 0f
        // 用 playWhenReady（用户是否想让它在播）而不是 isPlaying（此刻是否真的在播）：
        // seek / 换速的瞬间 playbackState 可能短暂离开 READY，isPlaying 会瞬间变 false，
        // 于是松手时会把正在播放的视频停掉，表现为「快进之后自动暂停」。
        player.playWhenReady = wasPlayingBeforeTurbo
    }

    fun startTurbo() {
        wasPlayingBeforeTurbo = player.playWhenReady
        turboSpeed = 2f
        player.setPlaybackSpeed(2f)
    }

    fun adjustTurbo(deltaX: Float) {
        if (turboSpeed <= 0f) return
        // 往右拖倍数变大、往左拖变小：方向跟着手走才直觉
        turboSpeed = (turboSpeed + deltaX / 220f).coerceIn(0.5f, 8f)
        player.setPlaybackSpeed(turboSpeed)
    }

    // 全屏 / 竖屏由用户自己选：全屏 = 横屏 + 收起系统栏；竖屏 = 保持正常方向和系统栏。
    // 默认竖屏，想全屏再点一下，不再一进播放页就强行全屏。
    //
    // 拆成两个 effect：恢复动作只挂在「离开本页」上（DisposableEffect(Unit)），
    // 切换全屏只走 LaunchedEffect(fullscreen)。共用一个 DisposableEffect(fullscreen) 时，
    // 每次切换都会先拆（恢复方向、弹出系统栏）再装（设回全屏），屏幕会闪一下。
    var fullscreen by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        onDispose {
            val activity = context as? android.app.Activity
            activity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            val window = activity?.window
            window
                ?.let {
                    androidx.core.view.WindowCompat
                        .getInsetsController(it, it.decorView)
                }?.show(
                    androidx.core.view.WindowInsetsCompat.Type
                        .systemBars(),
                )
        }
    }
    LaunchedEffect(fullscreen) {
        val activity = context as? android.app.Activity
        val window = activity?.window
        val controller =
            window?.let {
                androidx.core.view.WindowCompat
                    .getInsetsController(it, it.decorView)
            }
        controller?.systemBarsBehavior =
            androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (fullscreen) {
            activity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            controller?.hide(
                androidx.core.view.WindowInsetsCompat.Type
                    .systemBars(),
            )
        } else {
            activity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            controller?.show(
                androidx.core.view.WindowInsetsCompat.Type
                    .systemBars(),
            )
        }
    }

    LaunchedEffect(showControls, progress.isPlaying) {
        if (showControls && progress.isPlaying) {
            delay(2600)
            showControls = false
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        VideoSurface(player = player, modifier = Modifier.fillMaxSize())
        // 手势层：纵向拖动不消费，留给 pager 换视频；横向拖动消费，用来拖进度
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onTap = { showControls = !showControls },
                            onDoubleTap = doubleTap@{ offset ->
                                // 按左右三分区：左 1/3 后退 10 秒、右 1/3 前进 10 秒，
                                // 中间 1/3 不跳（避免误触），且要求总时长 > 15 秒、目标位置有效
                                val width = size.width.toFloat()
                                val position = player.currentPosition.coerceAtLeast(0L)
                                // 手势开始的一刻直接问播放器，不用等轮询（也就不会用到过期时长）
                                val total = player.duration.coerceAtLeast(0L)
                                if (offset.x >= width / 3f && offset.x <= width * 2f / 3f) {
                                    // 中间双击只切播放/暂停，不弹控制条：快进时保持画面干净
                                    if (player.isPlaying) player.pause() else player.play()
                                    return@doubleTap
                                }
                                val target =
                                    when {
                                        total <= 15_000L -> position
                                        offset.x < width / 3f -> (position - 10_000L).coerceAtLeast(0L)
                                        else -> (position + 10_000L).coerceAtMost(total)
                                    }
                                if (target != position) {
                                    player.seekTo(target)
                                    seekHint = if (target > position) seekForward10Label else seekBack10Label
                                    turboScope.launch {
                                        delay(700)
                                        seekHint = null
                                    }
                                }
                                // 双击只做跳转：不弹进度条、不弹中间按钮，画面保持干净
                            },
                        )
                    }.pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            var active = false
                            val holdJob =
                                turboScope.launch {
                                    delay(viewConfiguration.longPressTimeoutMillis)
                                    // 长按任意位置都是加速；几秒钟的短视频没必要（一下子就播完了）
                                    if (player.duration >= 5_000L) {
                                        active = true
                                        startTurbo()
                                    }
                                }
                            var lastX = down.position.x
                            val slop = viewConfiguration.touchSlop
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) break
                                if (active) {
                                    adjustTurbo(change.position.x - lastX)
                                    lastX = change.position.x
                                    change.consume()
                                } else {
                                    // 分界：手指先动就交给横向拖动去快进，按住不动到长按时长才进入加速。
                                    // 两套手势若同时生效，往右拖快进会被判成长按加速，两个一起动。
                                    val dx = change.position.x - down.position.x
                                    val dy = change.position.y - down.position.y
                                    if (dx * dx + dy * dy > slop * slop) {
                                        holdJob.cancel()
                                        break
                                    }
                                }
                            }
                            holdJob.cancel()
                            if (active) stopTurbo()
                        }
                    }.pointerInput(Unit) {
                        // 时长在每次拖动开始时取一次；播放器还没就绪就忽略这次拖动。
                        // 不把时长塞进 pointerInput 的 key —— 那会让手势层随进度更新反复重启。
                        var dragDuration = 0L
                        detectHorizontalDragGestures(
                            onDragStart = {
                                if (turboSpeed > 0f) return@detectHorizontalDragGestures
                                dragDuration = player.duration.takeIf { it > 0L } ?: 0L
                                if (dragDuration <= 0L) return@detectHorizontalDragGestures
                                progress.scrubTo(player.currentPosition.coerceAtLeast(0L))
                            },
                            onDragEnd = {
                                if (!progress.scrubbing) return@detectHorizontalDragGestures
                                val target = progress.shownPositionMs
                                player.seekTo(target)
                                progress.endScrub(target)
                            },
                            onDragCancel = {
                                // 节流 seek 可能没跟上最后一段距离，抬手时补一次
                                val target = progress.shownPositionMs
                                player.seekTo(target)
                                progress.endScrub(target)
                            },
                        ) { change, dragAmount ->
                            if (turboSpeed > 0f || !progress.scrubbing || dragDuration <= 0L) {
                                return@detectHorizontalDragGestures
                            }
                            change.consume()
                            // 横向拖动灵敏度调低（全屏宽 = 时长的 35%），避免一拖就飞过头
                            val deltaMs = (dragAmount / size.width * dragDuration * 0.35f).toLong()
                            val target = (progress.shownPositionMs + deltaMs).coerceIn(0L, dragDuration)
                            progress.scrubTo(target)
                            // 画面跟着手指走：节流 seek（80ms 一次），边拖边看到拖到了哪一帧
                            val now = System.currentTimeMillis()
                            if (now - lastScrubSeekAt > 80L) {
                                lastScrubSeekAt = now
                                player.seekTo(target)
                            }
                        }
                    },
        )
        // 双击跳转的一次性提示（给个即时反馈）
        seekHint?.let { hint ->
            Box(
                modifier =
                    Modifier
                        .align(Alignment.Center)
                        .background(Color.Black.copy(alpha = 0.55f), AppShapes.dot)
                        .padding(horizontal = PjmSpacing.Roomy, vertical = PjmSpacing.Small),
            ) {
                Text(hint, color = Color.White, fontWeight = FontWeight.Bold)
            }
        }
        // 播放失败：给出可读原因，而不是让用户对着一片黑猜。
        // 放在画面中央、且不随控制条显隐 —— 失败时用户最需要看到的就是这句话。
        playbackError?.let { failure ->
            Box(
                modifier =
                    Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = 32.dp)
                        .background(Color.Black.copy(alpha = 0.72f), AppShapes.item)
                        .padding(horizontal = PjmSpacing.Large, vertical = PjmSpacing.ScreenGutter),
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = stringResource(R.string.error_media_playback_failed),
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(PjmSpacing.Tight))
                    Text(
                        text = playbackFailureText(failure),
                        color = Color.White.copy(alpha = 0.8f),
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
        // 倍速角标只在顶部居中显示一处：两处并行、字号与格式还不一致时，看起来会像两个读数。
        // 全屏拖进度时不弹控制栏，只给一个中间的时间提示（控制栏可见时它自己会显示位置）。
        // 读 progress 的部分收进叶子 composable：拖动时位置每帧都在变，整页不该跟着重组。
        VideoScrubHint(progress = progress, visible = !showControls, modifier = Modifier.align(Alignment.Center))
        if (turboSpeed > 0f) {
            Box(
                modifier =
                    Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 88.dp)
                        .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(20.dp))
                        .padding(horizontal = PjmSpacing.Roomy, vertical = PjmSpacing.Tight),
            ) {
                Text(
                    text = String.format(java.util.Locale.US, "%.1fx", turboSpeed),
                    color = Color.White,
                    fontSize = 14.sp,
                )
            }
        }
        if (showControls) {
            Box(modifier = Modifier.fillMaxSize()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        // 中间按钮用实心白圆配深色图标：半透明黑圆压在画面上时，
                        // 遇到暗场景几乎看不见按钮边界。
                        // 54dp 的实心圆照旧由调用方的 modifier 给：组件内层的 size(48) 会被
                        // 这层固定约束夹成 54，命中区因此反而更大（原来也是这么写的）。
                        PjmIconButton(
                            icon = if (progress.isPlaying) Lucide.Pause else Lucide.Play,
                            contentDescription =
                                stringResource(if (progress.isPlaying) R.string.action_pause else R.string.action_play),
                            onClick = {
                                if (player.isPlaying) player.pause() else player.play()
                                showControls = true
                            },
                            modifier =
                                Modifier
                                    .size(54.dp)
                                    .background(Color.White.copy(alpha = 0.92f), CircleShape),
                            iconSize = PjmIconSize.Hero,
                            tint = Color.Black.copy(alpha = 0.8f),
                        )
                    }
                }
                // 控制条和发现页共用一份；全屏 / 竖屏切换：想躺着看就全屏，想竖着刷就保持竖屏
                VideoControlBar(
                    player = player,
                    progress = progress,
                    modifier = Modifier.align(Alignment.BottomCenter),
                    bottomPadding = if (fullscreen) 16.dp else 8.dp,
                    fullscreen = fullscreen,
                    onToggleFullscreen = {
                        fullscreen = !fullscreen
                        showControls = true
                    },
                )
            }
        }
    }
}
