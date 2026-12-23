package com.dhhxfggg.pjm.ui.screen.discovery

import android.app.Activity
import android.content.pm.ActivityInfo
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import com.composables.icons.lucide.Lock
import com.composables.icons.lucide.Lucide
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.ui.component.PjmCircularProgress
import com.dhhxfggg.pjm.ui.component.PjmDeleteConfirmDialog
import com.dhhxfggg.pjm.ui.component.PjmDivider
import com.dhhxfggg.pjm.ui.component.PjmEmptyState
import com.dhhxfggg.pjm.ui.component.PjmIconButton
import com.dhhxfggg.pjm.ui.share.EncryptedExportDialogs
import com.dhhxfggg.pjm.ui.share.encryptedEntriesForDiscovery
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.PjmStroke
import com.dhhxfggg.pjm.ui.theme.rememberIconPack
import com.dhhxfggg.pjm.ui.viewmodel.DiscoveryItem
import com.dhhxfggg.pjm.ui.viewmodel.DiscoveryMode
import com.dhhxfggg.pjm.ui.viewmodel.DiscoveryViewModel
import com.dhhxfggg.pjm.ui.viewmodel.SettingsViewModel
import kotlinx.coroutines.launch

/**
 * 发现页：从资源柜里随机推送媒体条目（图片、视频、B站视频、音频）。
 *
 * 本文件只保留页面级状态与整屏编排（分页、队列窗口、全屏、预测性返回）；
 * 各类型的渲染器见 `DiscoveryRenderers.kt` / `DiscoveryVideoRenderer.kt`，
 * 分类 Tab 与分享入口见 `DiscoveryComponents.kt`。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DiscoveryScreen(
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
    // 正在播放/缓冲的条目（按条目 id）：窗口裁剪必须避开它们，否则重建列表会打断解码器。
    //
    // 用单个 id 而不是一个 map：只有停稳的那一页会写入（`isActive = settledPage == page`），
    // 任何时刻真正在播的至多一条。用 map 时一旦某页的渲染器被销毁却没来得及回调「不再忙」，
    // 那个 id 就永久留在 map 里 —— 而 `canTrim` 依赖「map 为空」，
    // 于是一处漏回调会让发现页的窗口从此**永远不裁剪**，内存随浏览无界增长；
    // 用单个 id 时新页写 true 会直接覆盖旧值，没有任何累积的可能。
    var busyItemId by remember { mutableStateOf<Long?>(null) }
    var showDeleteConfirm by remember { mutableStateOf<DiscoveryItem?>(null) }

    // 右上角常驻「⋮」菜单的开合状态。
    // 分享与删除做成常驻入口，长按手势专门用于播放加速，两者不再抢同一个手势
    var itemMenuOpen by remember { mutableStateOf(value = false) }
    // 「导出带密码加密包」：口令弹窗打开期间保存待加密条目（关闭即释放）
    var encryptedExportEntries by remember { mutableStateOf<List<com.dhhxfggg.pjm.domain.util.EncryptedExport.Entry>?>(null) }
    // 后台协程里取提示文案用 applicationContext，避免持有 Activity
    val encryptedExportContext = context.applicationContext ?: context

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
        if (settledPage <= queueWindow.baseIndex && queueWindow.canLoadEarlier && busyItemId == null) {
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
    // 不在组合期读播放状态，播放状态变化只会唤醒这个协程，不会让整屏重组。
    // 播放/缓冲中传 false —— 播放中不动列表，避免重建页面打断正在用的解码器；
    // 播放一停这里会再发一次，VM 用同一个页序号把该裁的补上。
    LaunchedEffect(settledPage) {
        snapshotFlow { busyItemId == null }.collect { canTrim ->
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
                PjmCircularProgress(strokeWidth = PjmStroke.Ring)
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
                        PjmCircularProgress(strokeWidth = PjmStroke.Ring)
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
                                    busyItemId = item.displayId
                                } else {
                                    // 只清自己那一条：别的页正在播时不能被无关页的回调抹掉
                                    if (busyItemId == item.displayId) busyItemId = null
                                }
                            },
                            // ViewModel 专门为音频模式查了一张随机图片当兜底封面，
                            // 必须把它传下去（否则渲染器一直用默认 null）：
                            // 那会白跑一次随机查询，无内嵌封面的音频又永远显示灰色占位。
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
                        .padding(top = 56.dp, end = PjmSpacing.Normal),
            ) {
                // 「⋯」图形本身看不出是分享与删除的入口，补一行小字说明。
                // 小字只是视觉补充，语义由图标的 contentDescription 负责，避免读屏念两遍。
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    // 命中区 48dp、圆形底色仍是 40dp：装饰圈保持原视觉尺寸，
                    // 可点范围补到 Material 建议的最小触控目标，避免小圆钮难点中。
                    // 底衬单独画一层：PjmIconButton 是纯图标无底色，而这里压在不可预期的封面上，需要一圈底色保证可见。
                    Box(modifier = Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                        Box(
                            modifier =
                                Modifier
                                    .size(PjmSpacing.IconBox)
                                    .background(Color.Black.copy(alpha = 0.35f), CircleShape),
                        )
                        PjmIconButton(
                            icon = iconPack.actionMore,
                            contentDescription = stringResource(R.string.action_more),
                            onClick = { itemMenuOpen = true },
                            tint = Color.White,
                        )
                    }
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
                    // 与「直接分享」并排的加密出口：标准 AES-256 ZIP，口令由用户本次设定
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.encrypted_export_action)) },
                        leadingIcon = { Icon(Lucide.Lock, contentDescription = null) },
                        onClick = {
                            itemMenuOpen = false
                            encryptedExportEntries = encryptedEntriesForDiscovery(listOf(currentItem))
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
                        .padding(top = PjmSpacing.ScreenGutter)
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

    EncryptedExportDialogs(
        appContext = encryptedExportContext,
        choiceVisible = false,
        entries = encryptedExportEntries,
        onSharePlain = {},
        onExportEncrypted = {},
        onDismissChoice = {},
        onDismissPassword = { encryptedExportEntries = null },
    )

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
