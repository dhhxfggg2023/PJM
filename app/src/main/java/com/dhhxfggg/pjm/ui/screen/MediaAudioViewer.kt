package com.dhhxfggg.pjm.ui.screen

import android.content.ComponentName
import android.os.Build
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.composables.icons.lucide.*
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.service.AudioPlaybackService
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.domain.util.LrcParser
import com.dhhxfggg.pjm.domain.util.LyricsLocator
import com.dhhxfggg.pjm.domain.util.PlayMode
import com.dhhxfggg.pjm.domain.util.SleepTimerController
import com.dhhxfggg.pjm.ui.component.CompactActionButton
import com.dhhxfggg.pjm.ui.component.PjmIconButton
import com.dhhxfggg.pjm.ui.component.PjmTopBar
import com.dhhxfggg.pjm.ui.component.PlayerProgressBar
import com.dhhxfggg.pjm.ui.component.PlayerProgressState
import com.dhhxfggg.pjm.ui.component.formatPlaybackTime
import com.dhhxfggg.pjm.ui.component.rememberAudioInfo
import com.dhhxfggg.pjm.ui.component.rememberPlayerProgress
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.PjmMotion
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.rememberIconPack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

// 音频查看器。
//
// 播放本体在后台的媒体会话服务里，这一层只是控制端：
// 封面、进度、上一首/下一首、播放模式、队列与定时关闭。
// 播放模式必须成对写回（先关随机再设循环），否则会出现自相矛盾的组合。

// ---------------- 音频 ----------------

/** 文案资源留在 UI 层：领域层枚举保持纯 Kotlin，不认识 R.string */
@androidx.annotation.StringRes
internal fun playModeLabelRes(mode: PlayMode): Int =
    when (mode) {
        PlayMode.SEQUENTIAL -> R.string.play_mode_sequential
        PlayMode.REPEAT_ALL -> R.string.play_mode_repeat_all
        PlayMode.REPEAT_ONE -> R.string.play_mode_repeat_one
        PlayMode.SHUFFLE -> R.string.play_mode_shuffle
    }

/** 把模式成对写回播放器：保证不存在「随机 + 单曲循环」这种自相矛盾的组合 */
internal fun applyPlayMode(
    controller: MediaController?,
    mode: PlayMode,
) {
    val c = controller ?: return
    // 先关 shuffle 再设 repeat，最后按模式打开 shuffle：中间态不会出现随机 + 单曲循环
    c.shuffleModeEnabled = false
    c.repeatMode = mode.repeat
    if (mode.shuffle) c.shuffleModeEnabled = true
}

/** 模式图标：四个模式一眼能认出来 */
internal fun playModeIcon(mode: PlayMode) =
    when (mode) {
        PlayMode.SEQUENTIAL -> Lucide.ArrowRight
        PlayMode.REPEAT_ALL -> Lucide.Repeat
        PlayMode.REPEAT_ONE -> Lucide.Repeat1
        PlayMode.SHUFFLE -> Lucide.Shuffle
    }

/** 点过播放模式后，多久内不按播放器回读覆盖 UI（等 MediaController 的异步写入落地） */
internal const val MODE_SETTLE_MS = 600L

/**
 * 音频播放器（助眠/日常听歌）。
 *
 * 播放本体仍在后台的 MediaSessionService 里（退后台、熄屏都继续），
 * 这里只是控制端：封面、进度拖动、上一首/下一首、播放模式、队列、定时关闭。
 */
@androidx.annotation.OptIn(UnstableApi::class)
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AudioViewer(
    file: File,
    title: String,
    queue: List<FileEntity>,
    startIndex: Int,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    var controller by remember { mutableStateOf<MediaController?>(null) }
    var currentIndex by remember { mutableIntStateOf(startIndex) }
    // 进度/时长/播放状态交给共享状态（和发现页、视频页同一份实现），
    // 本层只留队列、播放模式这些低频标量
    val progress = rememberPlayerProgress(controller)
    // 播放模式：单一四态枚举（顺序、列表循环、单曲循环、随机）。
    // 拆成「随机开关 + 循环按钮」两个独立状态时，shuffle 与 REPEAT_MODE_ONE 会同时为真，
    // ExoPlayer 的实际行为变成「随机队列但永远重复当前这一首」，与界面显示完全对不上。
    var playMode by remember { mutableStateOf(PlayMode.SEQUENTIAL) }
    // 本地点按播放模式的时间戳，用来屏蔽随后 600ms 内轮询回读的旧值
    var lastModeSetAt by remember { mutableLongStateOf(0L) }
    // 定时关闭：状态由后台服务持有（SleepTimerController），
    // 页面只负责设置与显示 —— 定时器必须活在播放生命周期的持有者手里（#197）
    val sleepTimer by SleepTimerController.state.collectAsStateWithLifecycle()
    // 封面点一下 = 播放列表
    var showPlaylist by remember { mutableStateOf(false) }
    var showLyrics by remember { mutableStateOf(false) }
    // 定时关闭面板：就地展开在底栏按钮上方，不是浮窗（见 SleepTimerPanel 的说明）
    var showSleepTimer by remember { mutableStateOf(false) }
    // 面板展开时，系统返回先收起面板：不然按返回会直接退出播放器，
    // 用户想「不选了」只能精确点一下 ✕
    BackHandler(enabled = showSleepTimer) { showSleepTimer = false }

    // 整个音频分类就是播放队列：上一首/下一首/随机都能用，不用用户自己挑
    val queueFiles = remember(queue) { queue.map { CabinetManager.getFileFromEntity(context, it) } }
    val start = startIndex.coerceIn(0, (queueFiles.size - 1).coerceAtLeast(0))
    val currentFile = queueFiles.getOrNull(currentIndex) ?: file
    val info = rememberAudioInfo(currentFile)
    // 歌词：库里文件的物理名带 UUID 尾缀（`歌名_0123456789abcdef.mp3`），
    // 按物理名找同名 .lrc 永远找不到 —— 歌词整条功能不可达（#196）。
    // 改为按「去掉 UUID 尾缀的原名」跨分类目录匹配 .lrc。
    val lyrics by
        androidx.compose.runtime.produceState(emptyList<Pair<Long, String>>(), currentFile) {
            value =
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching {
                        val lrc = LyricsLocator.findLyricsFile(context, currentFile) ?: return@runCatching emptyList()
                        LrcParser.parse(lrc.readText())
                    }.getOrDefault(emptyList())
                }
        }

    // 队列不能只在控制器首次连上时设置一次：categoryFiles 初始为空列表（ViewModel 异步填充），
    // 若把首帧的单首队列固定到 MediaController，而 UI 按完整队列渲染，
    // 点第 N 首、上一首、下一首与随机播放都会失效。
    DisposableEffect(Unit) {
        val token =
            SessionToken(
                context,
                ComponentName(context, AudioPlaybackService::class.java),
            )
        val future = MediaController.Builder(context, token).buildAsync()
        future.addListener(
            {
                runCatching { future.get() }.getOrNull()?.let { c ->
                    // 连上就先同步一次播放模式：播放器里的成对开关是唯一事实来源，
                    // 避免首帧 UI 显示「顺序播放」而播放器其实还是上次的循环模式
                    playMode = PlayMode.fromPlayerFlags(c.shuffleModeEnabled, c.repeatMode)
                    controller = c
                }
            },
            ContextCompat.getMainExecutor(context),
        )
        onDispose { MediaController.releaseFuture(future) }
    }

    // 队列（绝对路径，顺序敏感）决定队列内容；内容快照在下面的协程里算，只有真的变了才重排
    val queueKey = remember(queueFiles) { queueFiles.map { it.absolutePath } }

    // 队列随 categoryFiles 到达与变化而更新，且只在内容真的变了时才重建：
    // 若把整份列表当作 LaunchedEffect 的 key，ViewModel 每次重发列表（哪怕只是删了库里另一首音频）
    // 都会 setMediaItems + prepare + play 重来一次，正在听的歌被打断并跳回起点。
    // snapshotFlow 在队列内容变化时直接发值，distinctUntilChanged 滤掉重发的同一份列表。
    val latestQueueKey by rememberUpdatedState(queueKey)
    LaunchedEffect(controller) {
        val c = controller ?: return@LaunchedEffect
        var appliedContent: String? = null
        snapshotFlow { latestQueueKey.joinToString("\n") }
            .distinctUntilChanged()
            .collect { content ->
                val keys = latestQueueKey
                val firstApply = appliedContent == null
                val items =
                    if (keys.isEmpty()) {
                        listOf(MediaItem.fromUri(file.toURI().toString()))
                    } else {
                        keys.map { MediaItem.fromUri(File(it).toURI().toString()) }
                    }
                // 内容变了也要接着放：记住当前音频与进度，重排后按 relativePath 找回同一首
                val playingUri =
                    c.currentMediaItem
                        ?.localConfiguration
                        ?.uri
                        ?.toString()
                val resumePosition = c.currentPosition.coerceAtLeast(0L)
                // 当前这首还在队列里就接着放它、接着原来的位置；被删掉了才退回第一首开头
                val found =
                    if (firstApply) {
                        -1
                    } else {
                        keys.indexOfFirst { path -> File(path).toURI().toString() == playingUri }
                    }
                val resumeIndex =
                    if (found >= 0) {
                        found
                    } else {
                        start.coerceIn(0, (items.size - 1).coerceAtLeast(0))
                    }
                val resumeMs = if (found >= 0) resumePosition else 0L
                // 用户暂停着就不替他续播：只有本来就该播（或首次进入）才 play
                val wasPlaying = c.playWhenReady
                c.setMediaItems(items, resumeIndex, resumeMs)
                c.prepare()
                if (firstApply || wasPlaying) c.play()
                appliedContent = content
            }
    }

    // 曲目下标与播放模式走播放器回调，不再按固定间隔整库轮询；进度和时长仍由共享状态负责。
    DisposableEffect(controller) {
        val c = controller
        if (c == null) return@DisposableEffect onDispose { }
        currentIndex = c.currentMediaItemIndex.coerceAtLeast(0)
        playMode = PlayMode.fromPlayerFlags(c.shuffleModeEnabled, c.repeatMode)
        val listener =
            object : Player.Listener {
                override fun onMediaItemTransition(
                    mediaItem: MediaItem?,
                    reason: Int,
                ) {
                    currentIndex = c.currentMediaItemIndex.coerceAtLeast(0)
                }

                override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                    if (SystemClock.elapsedRealtime() - lastModeSetAt > MODE_SETTLE_MS) {
                        playMode = PlayMode.fromPlayerFlags(c.shuffleModeEnabled, c.repeatMode)
                    }
                }

                override fun onRepeatModeChanged(repeatMode: Int) {
                    if (SystemClock.elapsedRealtime() - lastModeSetAt > MODE_SETTLE_MS) {
                        playMode = PlayMode.fromPlayerFlags(c.shuffleModeEnabled, c.repeatMode)
                    }
                }
            }
        c.addListener(listener)
        onDispose { c.removeListener(listener) }
    }

    // 定时关闭的计时与执行都在后台服务里（#197）：
    // 离开音频页时页面协程被取消，但服务照放不误 —— 定时器若活在页面上就等于没设。
    // 这里只保留「显示剩余时间」与「设置定时」两件事。

    val iconPack = rememberIconPack()
    // 整页配色跟随应用主题，与阅读器、其它查看器同一套口径。
    //
    // 以前这里是**无条件** Color.Black 底 + 白色文字：用户在浅色主题下点开一首歌，
    // 会突然跳进一个全黑页面，返回又跳回浅色 —— 与「查看器跟随主题」那次修复是同一类问题，
    // 只是音频页当时漏掉了（它自己画了一套 chrome）。
    //
    // 深色主题仍保留「模糊封面 + 黑底」的沉浸感；浅色主题用主题底色，
    // 封面只作为卡片出现，不再铺满整页（浅底上压一层黑模糊会糊掉文字对比度）。
    val scheme = MaterialTheme.colorScheme
    val isDark = scheme.surface.luminance() < 0.5f
    val pageBackground = if (isDark) Color.Black else scheme.background
    val contentColor = if (isDark) Color.White else scheme.onSurface
    val subtleColor = contentColor.copy(alpha = 0.65f)
    val backdrop = info?.artwork
    // 封面位图与压暗渐变只在封面变化时重建：每次重组都 asImageBitmap() 并新建 Brush 是纯开销
    val backdropBitmap = remember(backdrop) { backdrop?.asImageBitmap() }
    val scrimBrush =
        remember {
            Brush.verticalGradient(
                listOf(
                    Color.Black.copy(alpha = 0.45f),
                    Color.Black.copy(alpha = 0.75f),
                    Color.Black.copy(alpha = 0.94f),
                ),
            )
        }
    Box(modifier = Modifier.fillMaxSize().background(pageBackground)) {
        // 封面做整页背景：高斯模糊（API 31+）+ 纵向压暗，Poweramp 那种感觉
        if (isDark && backdropBitmap != null) {
            Image(
                bitmap = backdropBitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alpha = 0.55f,
                modifier =
                    Modifier
                        .fillMaxSize()
                        .then(
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                Modifier.blur(56.dp)
                            } else {
                                Modifier
                            },
                        ),
            )
            Box(modifier = Modifier.fillMaxSize().background(scrimBrush))
        }
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = PjmSpacing.ScreenGutter).padding(top = 88.dp, bottom = PjmSpacing.Panel),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // 封面：内嵌封面优先，没有就用类型图标
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(24.dp))
                        .background(scheme.surfaceVariant)
                        // 点封面 = 打开播放列表（不额外占按钮位）
                        .pointerInput(Unit) { detectTapGestures { showPlaylist = true } }
                        // 上下滑切上/下一首：图片、视频、音频三个查看器统一"上下翻页"
                        .pointerInput(currentIndex) {
                            var dy = 0f
                            detectVerticalDragGestures(
                                onDragStart = { dy = 0f },
                                onDragEnd = {
                                    val threshold = 48.dp.toPx()
                                    if (dy < -threshold) controller?.seekToNextMediaItem()
                                    if (dy > threshold) controller?.seekToPreviousMediaItem()
                                    dy = 0f
                                },
                                onDragCancel = { dy = 0f },
                            ) { _, amount -> dy += amount }
                        },
                contentAlignment = Alignment.Center,
            ) {
                val artwork = info?.artwork
                if (artwork != null) {
                    Image(
                        bitmap = artwork.asImageBitmap(),
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                } else {
                    Icon(
                        imageVector = iconPack.fileAudio,
                        contentDescription = null,
                        tint = scheme.onSurfaceVariant.copy(alpha = 0.55f),
                        modifier = Modifier.size(120.dp),
                    )
                }
            }
            Spacer(Modifier.height(28.dp))
            Text(
                text = info?.title?.takeIf { it.isNotBlank() } ?: title,
                color = contentColor,
                style = MaterialTheme.typography.headlineSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(PjmSpacing.Small))
            Text(
                text =
                    listOfNotNull(info?.artist, info?.album)
                        .filter { it.isNotBlank() }
                        .joinToString(" · ")
                        .ifBlank { stringResource(R.string.audio_default_title) },
                color = subtleColor,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            // 留白留在标题/歌手和进度条之间：封面贴在顶栏下面，
            // 歌名跟着封面走，控件贴底 —— 与封面尺寸无关。
            Spacer(Modifier.weight(1f))
            // 进度条 + 时间文本单独成叶子：只有它读每 500ms 变的 progress，
            // 整屏（封面 Image / blur(56.dp) / 渐变底 / 按钮行）不会跟着一起重组。
            AudioProgressLeaf(progress = progress, controller = controller, textColor = subtleColor)
            Spacer(Modifier.height(PjmSpacing.Small))
            // 底部槽位：平时是播放控制行，定时滚轮展开时换成滚轮。
            //
            // 用「互相替换」而不是「叠加」有两个原因：
            // 1. 这一页的高度是刚性的 —— 叠加时滚轮抢不到高度，最后一行胶囊会被压扁；
            // 2. 滚轮要露五行才读得出上下还有档位，五行的高度正好是控制行 + 留白能腾出来的。
            // 两者同时在场还会在切换的一瞬间把底部撑高一倍，所以用 AnimatedContent 管尺寸。
            AnimatedContent(
                targetState = showSleepTimer,
                transitionSpec = {
                    (fadeIn(PjmMotion.enter()) togetherWith fadeOut(PjmMotion.exit()))
                        .using(SizeTransform(clip = true))
                },
                contentAlignment = Alignment.BottomCenter,
                label = "sleep-timer-slot",
            ) { timerOpen ->
                if (timerOpen) {
                    SleepTimerPanel(
                        state = sleepTimer,
                        modifier = Modifier.fillMaxWidth().padding(top = PjmSpacing.Hair, bottom = PjmSpacing.Small),
                    )
                } else {
                    AudioTransportRow(
                        playMode = playMode,
                        progress = progress,
                        controller = controller,
                        queueSize = queue.size,
                        contentColor = contentColor,
                        subtleColor = subtleColor,
                        onPlayModeClick = {
                            // 先更新 UI 再写播放器：轮询 400ms 后才回读，先改状态按钮不会闪一下旧模式
                            val next = playMode.next()
                            playMode = next
                            lastModeSetAt = SystemClock.elapsedRealtime()
                            applyPlayMode(controller, next)
                        },
                        onOpenPlaylist = { showPlaylist = true },
                    )
                }
            }
            Spacer(Modifier.height(PjmSpacing.Hair))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(PjmSpacing.Compact, Alignment.CenterHorizontally),
            ) {
                if (lyrics.isNotEmpty()) {
                    CompactActionButton(
                        text = stringResource(R.string.player_lyrics),
                        icon = Lucide.Captions,
                        onClick = { showLyrics = true },
                    )
                }
                // 定时关闭：分钟制与按首数制共用一个入口，点哪个是哪个（两者严格互斥）
                CompactActionButton(
                    text =
                        when {
                            sleepTimer.songs > 0 -> stringResource(R.string.sleep_timer_songs, sleepTimer.songs)
                            sleepTimer.leftMs > 0L -> stringResource(R.string.sleep_timer_left, formatPlaybackTime(sleepTimer.leftMs))
                            else -> stringResource(R.string.audio_sleep_timer)
                        },
                    icon = Lucide.Timer,
                    // 面板开着也算「开启」：入口和它刚展开的面板是同一个控件
                    active = showSleepTimer || sleepTimer.minutes > 0 || sleepTimer.songs > 0,
                    onClick = { showSleepTimer = !showSleepTimer },
                )
            }
        }
        // 顶栏与其它页面同一个组件：以前这里用的是查表器专用的 ViewerTopBar
        // （黑色半透明浮层 + 写死白字），浅色主题下是一条黑边压在浅色页面上。
        // 底色透明、前景色跟随主题，压在页面背景上不会形成另一层色块。
        PjmTopBar(
            title = "",
            onBack = onBack,
            containerColor = Color.Transparent,
            contentColor = contentColor,
            modifier = Modifier.align(Alignment.TopCenter),
        )
        // 播放列表：整个音频分类都在队列里，点任意一首就切过去。
        //
        // 整页覆盖而不是底部浮层：浮层只露出下面一小截内容，列表稍长就要在
        // 几百 dp 的窗口里滚，而且手势和播放器进度条抢。整页之后列表铺满屏，
        // 返回也和其他页一致。
        if (showPlaylist) {
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background),
            ) {
                PjmTopBar(
                    title = stringResource(R.string.playlist_title, queue.size),
                    onBack = { showPlaylist = false },
                )
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    // 稳定 key：队列里插入/删除时，行状态不会按 index 错位
                    itemsIndexed(queue, key = { _, entity -> entity.relativePath }) { index, entity ->
                        val isCurrent = index == currentIndex
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        showPlaylist = false
                                        controller?.seekTo(index, 0L)
                                        controller?.play()
                                    }.background(
                                        if (isCurrent) {
                                            MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                                        } else {
                                            Color.Transparent
                                        },
                                    ).padding(horizontal = PjmSpacing.Large, vertical = PjmSpacing.Roomy),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = (index + 1).toString(),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.width(32.dp),
                            )
                            Text(
                                text = FileUtils.normalizedDisplayName(entity),
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (isCurrent) {
                                Icon(
                                    imageVector = Lucide.Play,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        // 歌词：内嵌歌词（LRC 格式）逐行显示，当前行高亮，点一句跳过去。整页覆盖，理由同上。
        if (showLyrics) {
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background),
            ) {
                PjmTopBar(title = stringResource(R.string.lyrics_title), onBack = { showLyrics = false })
                // 列表单独成叶子：只有它读每 500ms 变的 progress，页面本身不跟着重组
                LyricsList(
                    lyrics = lyrics,
                    progress = progress,
                    onSeekTo = { startMs -> controller?.seekTo(startMs) },
                )
            }
        }
    }
}

/**
 * 播放控制行：模式 / 上一首 / 播放暂停 / 下一首 / 队列。
 *
 * 单独成 composable 是为了和定时滚轮共用同一个槽位（两者互相替换）：
 * 同一块位置只能站一个，两个都留在场上会让底部在切换的一瞬间高一倍。
 */
@Composable
private fun AudioTransportRow(
    playMode: PlayMode,
    progress: PlayerProgressState,
    controller: MediaController?,
    queueSize: Int,
    contentColor: Color,
    subtleColor: Color,
    onPlayModeClick: () -> Unit,
    onOpenPlaylist: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceEvenly,
    ) {
        // 播放模式：一个按钮在四态里轮换（顺序 → 列表循环 → 单曲循环 → 随机）。
        // 两个独立开关会在「随机 + 单曲循环」同时打开时让 ExoPlayer 在随机队列里死循环同一首；
        // 单一枚举下不存在这种组合。
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            PjmIconButton(
                icon = playModeIcon(playMode),
                contentDescription = stringResource(R.string.play_mode_next),
                onClick = onPlayModeClick,
                tint =
                    if (playMode == PlayMode.SEQUENTIAL) {
                        subtleColor
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
            )
            // 大字号下模式名可能变长，限一行省略，避免把控制条撑破
            Text(
                stringResource(playModeLabelRes(playMode)),
                color = subtleColor,
                fontSize = 10.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        PjmIconButton(
            icon = Lucide.SkipBack,
            contentDescription = stringResource(R.string.cd_previous),
            onClick = { controller?.seekToPreviousMediaItem() },
            tint = contentColor,
            iconSize = 32.dp,
        )
        AudioPlayPauseButton(progress = progress, controller = controller)
        PjmIconButton(
            icon = Lucide.SkipForward,
            contentDescription = stringResource(R.string.cd_next),
            onClick = { controller?.seekToNextMediaItem() },
            tint = contentColor,
            iconSize = 32.dp,
        )
        // 队列入口：音频播放器不再有倍速按钮，这里补回一个同样大小的占位，
        // 让上一首/播放/下一首保持居中；右侧按钮是定时关闭的入口对齐位
        PjmIconButton(
            icon = Lucide.ListMusic,
            contentDescription = stringResource(R.string.playlist_title, queueSize),
            onClick = onOpenPlaylist,
            tint = subtleColor,
            iconSize = 24.dp,
        )
    }
}

/**
 * 定时关闭的档位：(分钟, 首数)。最后一项两项都是 0，表示关闭。
 *
 * 分钟制和按首数制本来互斥（设一个就清另一个），所以放进同一个滚轮：
 * 分成两个滚轮，用户还得先想「该拨哪一边」。
 */
private val SLEEP_OPTIONS: List<Pair<Int, Int>> =
    listOf(
        15 to 0,
        30 to 0,
        45 to 0,
        60 to 0,
        90 to 0,
        0 to 1,
        0 to 3,
        0 to 5,
        0 to 10,
        0 to 0,
    )

/**
 * 滚轮一行的高度。
 *
 * 30dp 一行、整块露 5 行（上下各两行淡影，中间那行是选中项）：
 * 只露 3 行时停在列表两端就只剩 2 行，读不出「上下还有没有档位」；
 * 5 行还能顺手把整块顶得更高 —— 手指不用够到屏幕最下沿。
 */
private val SLEEP_WHEEL_ROW = 30.dp

/** 滚轮中间那行的位置：整块高 5 行时是中点 */
private const val SLEEP_WHEEL_VISIBLE_ROWS = 5

/**
 * 定时关闭：一个上下拨的档位轮。
 *
 * ### 为什么是滚轮而不是一排按钮
 * 九档并排只能靠压字号塞进一行，看着就像一排标签；
 * 滚轮一次只露三行、中间那行就是选中项，上下拨到哪就是哪 ——
 * 这是闹钟、计时器这类「从固定的几档里挑一个」的通用形态，不用逐个扫过去。
 *
 * ### 为什么停手才写状态
 * 拖动过程中会连续跨过好几档，每跨一档写一次会让下面那颗入口胶囊的字来回跳。
 * 停手写一次，与「停在哪就是哪个」的直觉一致。
 *
 * 面板自己不收起：下面那颗胶囊就是它的开关（展开时是主色高亮），
 * 再点一次收起，系统返回也先收面板。
 */
@Composable
private fun SleepTimerPanel(
    state: SleepTimerController.State,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val initialIndex =
        remember(state.minutes, state.songs) {
            SLEEP_OPTIONS
                .indexOfFirst { it.first == state.minutes && it.second == state.songs }
                .takeIf { it >= 0 } ?: SLEEP_OPTIONS.lastIndex
        }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = initialIndex)
    val rowPx = with(LocalDensity.current) { SLEEP_WHEEL_ROW.toPx() }
    val haptic = LocalHapticFeedback.current

    // 正对着中线的是第几行（拖动中是小数）。用滚动位置算，**不读 layoutInfo**：
    // layoutInfo 是布局阶段的产物，在 item 里读拿到的永远是上一帧（首帧为空），
    // 结果是整轮所有档位都一样淡 —— 第一版就是这么错的。
    val centerPosition by remember(listState) {
        derivedStateOf { listState.firstVisibleItemIndex + listState.firstVisibleItemScrollOffset / rowPx }
    }

    // 滚轮每跨过一行给一次触感：与底栏胶囊、聊天发送同一档反馈
    LaunchedEffect(listState) {
        snapshotFlow { centerPosition.roundToInt() }
            .distinctUntilChanged()
            .drop(1)
            .collect { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
    }

    // 停手才落库。第一次 isScrollInProgress=false 必须丢掉：
    // 面板展开动画期间视口还不到 3 行高，那时算出的中间项是错的，
    // 直接写进去会把用户原来的定时改掉。
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }
            .distinctUntilChanged()
            .drop(1)
            .collect { scrolling ->
                if (scrolling) return@collect
                val (minutes, songs) = SLEEP_OPTIONS[centerPosition.roundToInt().coerceIn(SLEEP_OPTIONS.indices)]
                when {
                    minutes > 0 -> SleepTimerController.setMinutes(minutes)
                    songs > 0 -> SleepTimerController.setSongs(songs)
                    else -> SleepTimerController.clear()
                }
            }
    }

    Box(
        modifier =
            modifier
                .clip(AppShapes.card)
                // 底色取 surfaceVariant 的三分之一（与分段选择器的轨道同一口径）：
                // 面板属于页面内容，不该看起来是压在内容上的另一层 ——
                // 那正是被换掉的浮窗给人的感觉。也不能用 onSurface 的透明度：
                // 深色主题下这一页的底是纯黑，几个百分点的白压上去等于没画。
                .background(scheme.surfaceVariant.copy(alpha = 0.35f))
                .padding(horizontal = PjmSpacing.Compact, vertical = PjmSpacing.Small),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier.fillMaxWidth().height(SLEEP_WHEEL_ROW * SLEEP_WHEEL_VISIBLE_ROWS),
            contentAlignment = Alignment.Center,
        ) {
            // 中间那一行的选中带：滚轮靠它读出「现在停在哪」
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(SLEEP_WHEEL_ROW)
                        .clip(RoundedCornerShape(12.dp))
                        .background(scheme.primary.copy(alpha = 0.14f)),
            )
            LazyColumn(
                state = listState,
                // 上下各留两行：第一项和最后一项也能停到中线
                contentPadding = PaddingValues(vertical = SLEEP_WHEEL_ROW * (SLEEP_WHEEL_VISIBLE_ROWS / 2)),
                flingBehavior = rememberSnapFlingBehavior(listState),
                modifier = Modifier.fillMaxSize(),
            ) {
                itemsIndexed(SLEEP_OPTIONS) { index, option ->
                    // 离中线越远越淡越小：滚轮的「深度」全靠这个，不然五行一样重。
                    // 两行之内线性衰减，再远就压到最低档（不再继续变淡，否则等于消失）
                    val distance = abs(index - centerPosition).coerceAtMost(2f)
                    val weight = 1f - distance / 2f
                    Box(
                        modifier = Modifier.fillMaxWidth().height(SLEEP_WHEEL_ROW),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text =
                                when {
                                    option.first > 0 -> stringResource(R.string.sleep_timer_minutes_short, option.first)
                                    option.second > 0 -> stringResource(R.string.sleep_timer_songs_short, option.second)
                                    else -> stringResource(R.string.sleep_timer_off)
                                },
                            color = scheme.onSurface.copy(alpha = 0.22f + 0.78f * weight),
                            fontSize = (13f + 5f * weight).sp,
                            fontWeight = if (weight > 0.5f) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/**
 * 音频页的进度区（进度条 + 拖动气泡 + 两端时间）。
 *
 * 之所以单独成一个 composable：progress 每 500ms 变一次，这些读取如果留在 [AudioViewer] 顶层，
 * 整屏（封面 Image、blur(56.dp)、渐变底、按钮行）都会跟着每秒重组两次。
 */
@Composable
internal fun AudioProgressLeaf(
    progress: PlayerProgressState,
    controller: MediaController?,
    textColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    Box(modifier = Modifier.fillMaxWidth()) {
        PlayerProgressBar(
            progress = progress.fraction,
            onScrub = { fraction -> progress.scrubTo((fraction * progress.durationMs).toLong()) },
            onSeek = {
                val target = (it * progress.durationMs).toLong()
                controller?.seekTo(target)
                progress.endScrub(target)
            },
            activeColor = MaterialTheme.colorScheme.primary,
        )
        // 拖动时在上方冒一个时间气泡，松手才真正跳转
        if (progress.scrubbing) {
            Surface(
                modifier = Modifier.align(Alignment.TopCenter).offset(y = (-30).dp),
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.96f),
                shadowElevation = 3.dp,
            ) {
                Text(
                    text = formatPlaybackTime(progress.shownPositionMs),
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Hair),
                )
            }
        }
    }
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(formatPlaybackTime(progress.shownPositionMs), color = textColor, fontSize = 11.sp)
        Text(formatPlaybackTime(progress.durationMs), color = textColor, fontSize = 11.sp)
    }
}
