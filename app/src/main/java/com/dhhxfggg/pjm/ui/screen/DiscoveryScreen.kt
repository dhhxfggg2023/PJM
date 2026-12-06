package com.dhhxfggg.pjm.ui.screen

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.navigation.NavHostController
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
import com.dhhxfggg.pjm.ui.component.PjmButtonCaption
import com.dhhxfggg.pjm.ui.component.PjmCircularProgress
import com.dhhxfggg.pjm.ui.component.PjmDeleteConfirmDialog
import com.dhhxfggg.pjm.ui.component.PjmDivider
import com.dhhxfggg.pjm.ui.component.PjmEmptyState
import com.dhhxfggg.pjm.ui.component.PlayerProgressBar
import com.dhhxfggg.pjm.ui.component.VideoControlBar
import com.dhhxfggg.pjm.ui.component.VideoSurface
import com.dhhxfggg.pjm.ui.component.ZoomableCabinetImage
import com.dhhxfggg.pjm.ui.component.formatPlaybackTime
import com.dhhxfggg.pjm.ui.component.rememberAudioInfo
import com.dhhxfggg.pjm.ui.component.rememberIsAppVisible
import com.dhhxfggg.pjm.ui.component.rememberPlayerProgress
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.rememberIconPack
import com.dhhxfggg.pjm.ui.viewmodel.DiscoveryItem
import com.dhhxfggg.pjm.ui.viewmodel.DiscoveryMode
import com.dhhxfggg.pjm.ui.viewmodel.DiscoveryViewModel
import com.dhhxfggg.pjm.ui.viewmodel.SettingsViewModel
import kotlinx.coroutines.launch

/**
 * 发现页：从资源柜里随机推送媒体条目（图片、视频、B站视频、音频）。
 */
@OptIn(ExperimentalFoundationApi::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
fun DiscoveryScreen(
    navController: NavHostController,
    bottomPadding: Dp = 0.dp,
    isFullScreen: Boolean = false,
    onFullScreenChange: (Boolean) -> Unit = {},
    viewModel: DiscoveryViewModel = hiltViewModel(),
    settingsViewModel: SettingsViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    // 浏览队列窗口：页序号保持全局（baseIndex + 窗口内下标），裁头只抬 baseIndex，
    // 当前页的位置和内容都不变。items 与 baseIndex 必须来自同一份状态，
    // 否则会出现「新列表配老页号」的错位帧（正是要避免的可见跳变）。
    val queueWindow by viewModel.window.collectAsStateWithLifecycle()
    // 每次导航回发现页都按设置里的默认分类重新定一次（VM 会跨导航存活，必须显式重放）
    LaunchedEffect(Unit) { viewModel.applyDefaultMode() }
    val settingsState by settingsViewModel.uiState.collectAsStateWithLifecycle()
    val predictiveBackEnabled = settingsState.settings.predictiveBackEnabled

    val context = LocalContext.current
    val hapticFeedback = LocalHapticFeedback.current
    val activity = context as? Activity

    val iconPack = rememberIconPack()

    val shareContentTitle = stringResource(R.string.chooser_title_share_content)

    var isInteractionLocked by remember { mutableStateOf(value = false) }
    val scope = rememberCoroutineScope()
    val pagerState =
        rememberPagerState(
            // 总页数用全局页序号：包含已被裁掉的头部，裁剪不会改变当前页位置
            pageCount = { queueWindow.pageCount },
        )
    // 正在播放/缓冲的页（按条目 id）：窗口裁剪必须避开它们，否则重建列表会打断解码器。
    // 只有激活页会写入，切走/销毁时移除，平时最多 1 条。
    val busyItemIds = remember { mutableStateMapOf<Long, Boolean>() }
    var showDeleteConfirm by remember { mutableStateOf<DiscoveryItem?>(null) }

    // 右上角常驻「⋮」菜单的开合状态。
    // 分享与删除做成常驻入口，长按手势专门用于播放加速，两者不再抢同一个手势
    var itemMenuOpen by remember { mutableStateOf(value = false) }

    // 预测性返回：全屏观感下拖动返回手势时画面跟着缩小，松手才退出全屏
    var backProgress by remember { mutableFloatStateOf(0f) }
    if (predictiveBackEnabled) {
        PredictiveBackHandler(enabled = isFullScreen) { progress ->
            try {
                progress.collect { event -> backProgress = event.progress }
                onFullScreenChange(false)
            } finally {
                backProgress = 0f
            }
        }
    } else {
        BackHandler(enabled = isFullScreen) {
            backProgress = 0f
            onFullScreenChange(false)
        }
    }

    LaunchedEffect(isFullScreen) {
        activity?.let {
            val window = it.window
            val controller = WindowInsetsControllerCompat(window, window.decorView)
            if (isFullScreen) {
                it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                controller.hide(WindowInsetsCompat.Type.systemBars())
                controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            } else {
                it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }
    // 全屏状态被提升到导航层、跨路由存活。若在全屏时从外部跳走而没有这段清理，
    // 界面会被永久锁在横屏加隐藏系统栏的状态，用户只能杀进程。
    DisposableEffect(Unit) {
        onDispose {
            activity?.let { act ->
                act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                WindowInsetsControllerCompat(act.window, act.window.decorView)
                    .show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    // 副作用与播放器激活态都基于「已停稳的页」，而不是「当前页」。
    //
    // 直接读 `pagerState.currentPage` 有两处问题：
    //  1) 顶层 `LaunchedEffect(pagerState.currentPage, ...)` 属于组合期读取快照状态，
    //     每次翻页都会重组整个 DiscoveryScreen（含模式 Tab 与所有已组合页面）；
    //  2) 每页用 `isActive = (currentPage == page)` 时，滑动刚过阈值旧页就 release、
    //     新页 setMediaItem 并 prepare()，来回抖动还会反复重建解码器。
    //
    // `settledPage` 只在页面真正停稳后变化（derivedStateOf 有缓存，滑动过程不触发重组）；
    // `LaunchedEffect` 的读取发生在 effect 体内，不构成组合期读取。
    val settledPage by remember { derivedStateOf { pagerState.settledPage } }
    val isPagerScrolling by remember { derivedStateOf { pagerState.isScrollInProgress } }

    // 向左滑到窗口第一页时，把缓存的历史装回去（播放停稳后才操作，避免重建正在用的解码器）
    LaunchedEffect(settledPage, queueWindow.baseIndex) {
        if (settledPage <= queueWindow.baseIndex && queueWindow.canLoadEarlier && busyItemIds.isEmpty()) {
            viewModel.loadEarlier()
        }
    }

    LaunchedEffect(settledPage, queueWindow.baseIndex, queueWindow.items.size) {
        isInteractionLocked = false
        if (queueWindow.items.isNotEmpty() && (settledPage >= (queueWindow.pageCount - 2))) {
            viewModel.loadMoreItems()
        }
    }

    // 逐张记录「真的看过」：只有翻到并停稳的那一张才算，未翻到的条目不受牵连。
    //
    // 用 settledPage 而不是 currentPage：翻页动画期间被划过的那几张并没有真正停留观看，
    // 过早计入会重演「取批即算看过」的问题。
    // 去重集合按 mode 重建（切分类时才丢弃），同一个路径只写一次库。
    val viewedPaths = remember(uiState.mode) { mutableSetOf<String>() }
    LaunchedEffect(settledPage, queueWindow.baseIndex, queueWindow.items.size) {
        val shown = queueWindow.itemAt(settledPage) ?: return@LaunchedEffect
        val path = shown.entity.relativePath
        if (viewedPaths.add(path)) viewModel.markViewed(path)
    }

    // 把「全局页号 + 现在能不能裁剪」回传给 ViewModel。canTrim 用 snapshotFlow 收集，
    // 不在组合期读 busyItemIds，播放状态变化只会唤醒这个协程，不会让整屏重组。
    // 播放/缓冲中传 false —— 播放中不动列表，避免重建页面打断正在用的解码器；
    // 播放一停这里会再发一次，VM 用同一个页序号把该裁的补上。
    LaunchedEffect(settledPage) {
        snapshotFlow { busyItemIds.isEmpty() }.collect { canTrim ->
            viewModel.onPageSettled(settledPage, canTrim)
        }
    }

    val finalBottomPadding = if (isFullScreen) 0.dp else bottomPadding

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(color = if (isFullScreen) Color.Black else Color.Transparent)
                .graphicsLayer {
                    if (isFullScreen) {
                        translationX = size.width * 0.18f * backProgress
                        val s = 1f - 0.05f * backProgress
                        scaleX = s
                        scaleY = s
                    }
                },
    ) {
        if (queueWindow.items.isEmpty() && uiState.isLoading) {
            // 还在加载：显示转圈
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                PjmCircularProgress(strokeWidth = 3.dp)
            }
        } else if (queueWindow.items.isEmpty()) {
            // 加载完成但确实没有内容：只有上面那个分支时，空库会一直转圈，
            // 用户以为卡住了，实际是没有东西可看。
            Box(
                modifier = Modifier.fillMaxSize().padding(horizontal = PjmSpacing.ScreenGutter),
                contentAlignment = Alignment.Center,
            ) {
                PjmEmptyState(
                    icon = iconPack.stateEmpty,
                    title = stringResource(R.string.discovery_empty_title),
                    description = stringResource(R.string.discovery_empty_hint),
                )
            }
        } else {
            VerticalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize(),
                beyondViewportPageCount = 1,
                userScrollEnabled = !isInteractionLocked,
                // 页序号是全局的，key 也必须按全局页号取条目：裁头前后可见页的 key 不变，
                // 页面状态（播放器/图片缩放）不会被重置。
                key = { page -> queueWindow.itemAt(page)?.displayId ?: (-page - 1L) },
            ) { page ->
                val item = queueWindow.itemAt(page)
                if (item == null) {
                    // 页号在范围内但内容还没就绪（正常不会发生）：显示占位，绝不崩
                    Box(
                        modifier = Modifier.fillMaxSize().background(Color.Black),
                        contentAlignment = Alignment.Center,
                    ) {
                        PjmCircularProgress(strokeWidth = 3.dp)
                    }
                } else {
                    Box(modifier = Modifier.fillMaxSize()) {
                        DiscoveryItemRenderer(
                            item = item,
                            // 用 settledPage：页面停稳后才成为激活项，避免滑动过半时
                            // 播放器在两个页面之间来回抢占用/释放、反复 prepare 解码器。
                            isActive = (settledPage == page),
                            isScrolling = isPagerScrolling,
                            isFullScreen = isFullScreen,
                            bottomPadding = finalBottomPadding,
                            onToggleFullScreen = { onFullScreenChange(!isFullScreen) },
                            onLockChange = { isInteractionLocked = it },
                            onLongPress = {
                                // 长按只做触感反馈，播放与查看器内部用它实现加速
                                hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                            },
                            onVideoEnded = {
                                // 自动连播：播完就滚到下一项（跨 视频 / B站视频 两种模式都适用）
                                val lastPage = queueWindow.baseIndex + queueWindow.items.size - 1
                                val next = (pagerState.currentPage + 1).coerceAtMost(lastPage)
                                if (next > pagerState.currentPage) {
                                    scope.launch { pagerState.animateScrollToPage(next) }
                                }
                                viewModel.loadMoreItems()
                            },
                            // 播放/缓冲中不让 VM 裁窗口（onPageSettled 会收到 canTrim=false）
                            onPlaybackBusyChange = { busy ->
                                if (busy) {
                                    busyItemIds[item.displayId] = true
                                } else {
                                    busyItemIds.remove(item.displayId)
                                }
                            },
                            // ViewModel 专门为音频模式查了一张随机图片当兜底封面，
                            // 旧实现从没把它传下去（渲染器一直用默认 null）：
                            // 既白跑一次随机查询，无内嵌封面的音频又永远显示灰色占位。
                            audioCoverPath = uiState.audioCoverPath,
                        )
                    }
                }
            }
        }

        // 操作入口固定在右上角，整屏只渲染这一个菜单：菜单写进每个 pager 页面时，
        // 翻页时前后几页会各弹一个，看起来像冒出好几个分享与删除入口
        val currentItem = queueWindow.itemAt(settledPage)
        if (!isFullScreen && currentItem != null) {
            Box(
                modifier =
                    Modifier
                        .align(Alignment.TopEnd)
                        .statusBarsPadding()
                        // 往下挪：顶部有进度条/模式切换时会盖住这颗按钮，点不到
                        .padding(top = 56.dp, end = 12.dp),
            ) {
                // 「⋯」图形本身看不出是分享与删除的入口，补一行小字说明。
                // 小字只是视觉补充，语义由图标的 contentDescription 负责，避免读屏念两遍。
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    // 命中区 48dp、圆形底色仍是 40dp：装饰圈保持原视觉尺寸，
                    // 可点范围补到 Material 建议的最小触控目标，避免小圆钮难点中。
                    IconButton(
                        onClick = { itemMenuOpen = true },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Box(
                            modifier =
                                Modifier
                                    .size(PjmSpacing.IconBox)
                                    .background(Color.Black.copy(alpha = 0.35f), CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(iconPack.actionMore, contentDescription = stringResource(R.string.action_more), tint = Color.White)
                        }
                    }
                    PjmButtonCaption(
                        caption = stringResource(R.string.hint_more_actions),
                        color = Color.White.copy(alpha = 0.7f),
                    )
                }
                DropdownMenu(expanded = itemMenuOpen, onDismissRequest = { itemMenuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.action_share)) },
                        leadingIcon = { Icon(iconPack.actionShare, contentDescription = null) },
                        onClick = {
                            itemMenuOpen = false
                            shareDiscoveryItem(context, currentItem, shareContentTitle)
                        },
                    )
                    PjmDivider()
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.action_delete), color = Color.Red.copy(alpha = 0.9f)) },
                        leadingIcon = {
                            Icon(iconPack.actionDelete, contentDescription = null, tint = Color.Red.copy(alpha = 0.9f))
                        },
                        onClick = {
                            itemMenuOpen = false
                            showDeleteConfirm = currentItem
                        },
                    )
                }
            }
        }

        if (!isFullScreen) {
            // 切换条做成**浅色玻璃胶囊**而不是「黑底半透明」。
            //
            // ### 为什么不能黑底
            // 这一条下面是用户自己的图片/视频封面，颜色不可预期。
            // 实测在浅色封面（白墙、文档截图）上，黑底 40% 压成一片中灰，
            // 未选中文案（白 70%）几乎读不出来，选中项（主色蓝）也发灰 ——
            // 四个分类名糊成一团，看起来像界面坏了。
            //
            // 浅色玻璃 + 描边在明暗封面上都能立住：
            // 底色跟着主题的 surface 走，深色主题下它自然变深。
            Surface(
                modifier =
                    Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 16.dp)
                        .statusBarsPadding(),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.76f),
                shape = MaterialTheme.shapes.extraLarge,
                border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
            ) {
                Row(modifier = Modifier.padding(horizontal = 5.dp, vertical = 5.dp)) {
                    DiscoveryModeTab(stringResource(R.string.mode_bili_videos), uiState.mode == DiscoveryMode.BILI_VIDEOS) {
                        viewModel.setMode(DiscoveryMode.BILI_VIDEOS)
                    }
                    DiscoveryModeTab(
                        stringResource(R.string.mode_images),
                        uiState.mode == DiscoveryMode.IMAGES,
                    ) { viewModel.setMode(DiscoveryMode.IMAGES) }
                    DiscoveryModeTab(
                        stringResource(R.string.mode_videos),
                        uiState.mode == DiscoveryMode.VIDEOS,
                    ) { viewModel.setMode(DiscoveryMode.VIDEOS) }
                    DiscoveryModeTab(
                        stringResource(R.string.cat_short_audios),
                        uiState.mode == DiscoveryMode.AUDIOS,
                    ) { viewModel.setMode(DiscoveryMode.AUDIOS) }
                }
            }
        }
    }

    if (showDeleteConfirm != null) {
        val item = showDeleteConfirm ?: return
        // 统一使用可勾选的删除确认弹窗，避免一次删除整组候选
        PjmDeleteConfirmDialog(
            title = stringResource(R.string.dialog_delete_title),
            candidates = listOf(item.entity),
            message = stringResource(R.string.dialog_delete_msg_discovery),
            onDismiss = { showDeleteConfirm = null },
            onConfirm = {
                viewModel.deleteFile(item.entity)
                showDeleteConfirm = null
            },
        )
    }
}

/**
 * 音频发现页：封面 + 标题/艺术家 + 官方 PlayerView 控制条。
 * 播放器仍从复用池借，切页即释放，和视频页一致；播完自动连播由 onAudioEnded 驱动。
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
fun DiscoveryAudioRenderer(
    item: DiscoveryItem.Audio,
    isActive: Boolean,
    isScrolling: Boolean,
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
            Spacer(Modifier.height(24.dp))
            Text(
                text = info?.title ?: FileUtils.normalizedDisplayName(item.entity),
                color = Color.White,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(6.dp))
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
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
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
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(formatPlaybackTime(progress.shownPositionMs), color = Color.White.copy(alpha = 0.7f), fontSize = 11.sp)
            Text(formatPlaybackTime(progress.durationMs), color = Color.White.copy(alpha = 0.7f), fontSize = 11.sp)
        }
        Column(
            modifier = Modifier.align(Alignment.CenterHorizontally),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            IconButton(
                onClick = { if (progress.isPlaying) player?.pause() else player?.play() },
                modifier = Modifier.size(64.dp),
            ) {
                Icon(
                    imageVector = if (progress.isPlaying) Lucide.Pause else Lucide.Play,
                    contentDescription = stringResource(if (progress.isPlaying) R.string.action_pause else R.string.action_play),
                    tint = Color.White,
                    modifier = Modifier.size(44.dp),
                )
            }
        }
    }
}

/**
 * 渲染单个发现条目：按类型分派到图片、视频或音频。
 *
 * @param item 待渲染的条目
 * @param isActive 当前是否是该条目的激活页
 */
@Composable
fun DiscoveryItemRenderer(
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
fun DiscoveryImageRenderer(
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
 * 视频类发现条目的渲染与播放控制。
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
fun DiscoveryVideoRenderer(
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
                Text(seekLabel, color = Color.White, modifier = Modifier.padding(16.dp), fontWeight = FontWeight.Bold)
            }
        }

        if (showControls && !progress.isPlaying) {
            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                IconButton(onClick = { exoPlayer?.play() }) {
                    Icon(
                        Lucide.Play,
                        stringResource(R.string.action_play),
                        modifier = Modifier.size(80.dp),
                        tint = Color.White.copy(alpha = 0.8f),
                    )
                }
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

/**
 * 圆形操作图标，用于分享或删除条目。
 */
@Composable
fun DiscoveryActionIcon(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: Color = Color.White,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        modifier =
            Modifier
                .background(Color.Black.copy(alpha = 0.3f), CircleShape)
                .size(48.dp),
    ) {
        Icon(icon, label, tint = tint)
    }
}

/**
 * 发现模式切换的分类标签。
 *
 * 选中项**垫一层主色胶囊**，未选中只留文字 —— 与底栏选中态的
 * 「靠形状而非仅靠颜色」同一套语言，弱视用户也能分辨。
 *
 * 未选中文字用 `onSurfaceVariant` 而不是半透明白：
 * 这一条下面是用户自己的封面图，颜色不可预期，白色在浅色封面上会消失。
 */
@Composable
fun DiscoveryModeTab(
    text: String,
    isSelected: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
        color = if (isSelected) scheme.onPrimary else scheme.onSurfaceVariant,
        maxLines = 1,
        modifier =
            Modifier
                .clip(MaterialTheme.shapes.extraLarge)
                .background(if (isSelected) scheme.primary else Color.Transparent)
                .clickable(onClick = onClick)
                .padding(horizontal = 13.dp, vertical = 7.dp),
    )
}

/**
 * 通过系统分享当前发现条目。
 *
 * 统一走 [ShareUtils]：MIME 由真实文件类型推导，并写入 ClipData 保证读权限随 Intent 授予。
 */
private fun shareDiscoveryItem(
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
private fun ExoPlayer.isPlaybackBusy(): Boolean = playWhenReady && (isPlaying || playbackState == Player.STATE_BUFFERING)

/** 音频没有内嵌封面时的占位：居中音符图标 + 淡背景 */
@Composable
private fun AudioCoverPlaceholder(iconPack: com.dhhxfggg.pjm.ui.theme.IconPack) {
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
