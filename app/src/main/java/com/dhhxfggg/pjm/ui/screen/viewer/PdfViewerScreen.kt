package com.dhhxfggg.pjm.ui.screen.viewer

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.DocumentPositionStore
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.ui.component.PjmCircularProgress
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.screen.ViewerTopBar
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors
import kotlin.coroutines.coroutineContext

/**
 * 渲染宽度的上限。
 *
 * 按视口宽度渲染就够了，超采样只换来内存翻倍；但也必须有上限：
 * 平板横屏时视口可能有 2560px，一张 A4 页按整宽渲染即位图面积暴涨。
 */
private const val MAX_RENDER_WIDTH = 2048

/** 不透明白色的 ARGB 值。位图初始是透明的，落笔前必须整片刷白。 */
private const val OPAQUE_WHITE_ARGB = -1

/**
 * 页内可滚动的高度阈值。
 *
 * 渲染高度超过视口这个倍数才提示「可上下滚动」：A4 页在手机上通常略高于视口，
 * 一进入就弹提示会变成噪音。
 */
private const val SCROLL_HINT_RATIO = 1.05f

/**
 * PDF 阅读器：`PdfRenderer` 按页渲染成位图，横向翻页，页内可纵向滚动。
 *
 * ### 为什么不用第三方 PDF 库
 * 系统自带的 `PdfRenderer` 只做「把某一页画成位图」这一件事，正好够用。
 * 选区、目录、注释都不在支持范围内，而这些能力无论用哪个库都要基于页位图自己重建，
 * 换库换不来它们，只会多背几 MB 的 native 依赖。
 *
 * ### 渲染策略
 * 位图只在需要时按视口宽度渲染 —— 整本按原始分辨率预渲染会立刻 OOM。
 * `PdfRenderer` 不是线程安全的，所有渲染与关闭都串行在同一条专用线程上。
 *
 * @param file 待打开的 PDF
 * @param title 顶栏标题，通常是资源柜里的显示名
 * @param onBack 返回上一页
 */
@Composable
internal fun PdfViewerScreen(
    file: File,
    title: String,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    var state by remember(file.absolutePath) { mutableStateOf<PdfOpenState>(PdfOpenState.Loading) }
    LaunchedEffect(file.absolutePath) {
        // 打开过程用 NonCancellable：`withContext` 在协程被取消时会**丢弃已经算完的结果**，
        // 而这里的结果持有一个 native 渲染器与一个文件描述符 —— 丢了就再也没人关得掉。
        // 因此先让它跑完，之后由下面的 isActive 判断该不该交给界面。
        val opened = withContext(NonCancellable + Dispatchers.IO) { openPdf(file) }
        if (coroutineContext.isActive) {
            state = opened
        } else {
            // 已经离开这一页：结果没人会用，就地关掉
            (opened as? PdfOpenState.Ready)?.document?.close()
        }
    }
    // 文档持有一个 native 句柄与一条专用线程，必须跟着「当前打开的那一份」释放：
    // 离开组合、或换了一个文件（ready 变成 null / 新实例）时关闭旧的，
    // 否则每进出一次 PDF 就漏一个句柄，最终任何文件都打不开。
    val ready = state as? PdfOpenState.Ready
    DisposableEffect(ready) {
        onDispose { ready?.document?.close() }
    }
    val openWithSystemApp: () -> Unit = { FileUtils.openFileWithSystemApp(context, file) }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        when (val current = state) {
            PdfOpenState.Loading -> PdfLoading()
            // 加密包与损坏包分开说：前者是「换个应用输密码」，后者是「文件要重新拿」。
            // 合成一句「打不开」用户就不知道下一步该做什么。
            PdfOpenState.Encrypted ->
                PdfOpenProblem(
                    titleRes = R.string.pdf_encrypted,
                    hintRes = R.string.pdf_encrypted_hint,
                    onOpenWithSystemApp = openWithSystemApp,
                )
            PdfOpenState.Failed ->
                PdfOpenProblem(
                    titleRes = R.string.pdf_load_failed,
                    hintRes = R.string.pdf_load_failed_hint,
                    onOpenWithSystemApp = openWithSystemApp,
                )
            is PdfOpenState.Ready -> PdfPages(document = current.document, title = title, file = file, onBack = onBack)
        }
        // 加载中与失败态也要能返回：否则失败时无路可走。
        if (state !is PdfOpenState.Ready) {
            ViewerTopBar(title = title, onBack = onBack, modifier = Modifier.align(Alignment.TopCenter))
        }
    }
}

@Composable
private fun PdfPages(
    document: PdfDocument,
    title: String,
    file: File,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val pageCount = document.pageCount.coerceAtLeast(1)
    // 位置键用资源柜内相对路径：绝对路径在恢复出厂/换设备后会变，续读会永续失效
    val positionKey =
        remember(file.absolutePath) {
            runCatching { CabinetManager.getRelativePath(context, file) }
                .getOrElse { file.absolutePath }
        }
    // 上次读到第几页：这是「重进不重置」的一部分（PDF 过去每次都从第 1 页开始）。
    // 按实际页数收窄：文档换成更短的版本时不会落到不存在的页。
    val resumedPage =
        remember(positionKey, pageCount) {
            DocumentPositionStore.pageOf(context, positionKey).coerceIn(0, pageCount - 1)
        }
    val pagerState = rememberPagerState(initialPage = resumedPage) { pageCount }
    // 只记「停稳」的页：滑动过程中每帧都写一次 SharedPreferences 是纯浪费
    LaunchedEffect(pagerState, positionKey) {
        snapshotFlow { pagerState.settledPage }.collect { page ->
            DocumentPositionStore.savePage(context, positionKey, page)
        }
    }
    var chromeVisible by remember { mutableStateOf(true) }
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val viewportWidthPx = with(density) { maxWidth.toPx() }.toInt().coerceAtLeast(1)
        val pageIndicator = stringResource(R.string.pdf_page_indicator, pagerState.currentPage + 1, pageCount)
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
            // 只多留一页：每页都持有一张位图，预取太多会成倍吃内存。
            beyondViewportPageCount = 1,
        ) { index ->
            PdfPage(
                document = document,
                index = index,
                targetWidthPx = viewportWidthPx,
                onToggleChrome = { chromeVisible = !chromeVisible },
            )
        }
        // 页码常显：不用唤出顶栏也知道读到第几页
        Text(
            text = pageIndicator,
            color = Color.White.copy(alpha = 0.6f),
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = PjmSpacing.Roomy, bottom = PjmSpacing.Compact),
        )
        AnimatedVisibility(
            visible = chromeVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            ViewerTopBar(title = title + "  ·  " + pageIndicator, onBack = onBack)
        }
    }
}

@Composable
private fun PdfPage(
    document: PdfDocument,
    index: Int,
    targetWidthPx: Int,
    onToggleChrome: () -> Unit,
) {
    // 以「页码 + 目标宽度」为 key：宽度变化（旋转/分屏）必须重渲染，
    // 否则旧位图会被拉伸成糊的。
    val bitmap by
        produceState<Bitmap?>(initialValue = null, index, targetWidthPx) {
            value = withContext(Dispatchers.IO) { document.renderPage(index, targetWidthPx) }
        }
    val current = bitmap
    Box(modifier = Modifier.fillMaxSize()) {
        if (current == null) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                PjmCircularProgress(color = Color.White)
            }
        } else {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val viewportHeightPx = with(LocalDensity.current) { maxHeight.toPx() }
                // 滚动层不能用 fillMaxSize：滚动内容的最大高度是无穷，
                // fillMaxSize 会把高度压成 0，整页内容直接消失。
                Box(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState()),
                ) {
                    Image(
                        bitmap = remember(current) { current.asImageBitmap() },
                        contentDescription = null,
                        contentScale = ContentScale.FillWidth,
                        modifier = Modifier.fillMaxWidth().background(Color.White),
                    )
                }
                if (current.height > viewportHeightPx * SCROLL_HINT_RATIO) {
                    Text(
                        text = stringResource(R.string.reader_page_scroll_hint),
                        color = Color.White.copy(alpha = 0.55f),
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 40.dp),
                    )
                }
            }
        }
        // 点击切换顶栏显隐。放在最外层：位图未就绪时也要能唤出顶栏返回。
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) { detectTapGestures { onToggleChrome() } },
        )
    }
}

@Composable
private fun PdfLoading() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            PjmCircularProgress(color = Color.White)
            Spacer(Modifier.height(PjmSpacing.Normal))
            Text(
                text = stringResource(R.string.pdf_loading),
                color = Color.White.copy(alpha = 0.7f),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun PdfOpenProblem(
    @androidx.annotation.StringRes titleRes: Int,
    @androidx.annotation.StringRes hintRes: Int,
    onOpenWithSystemApp: () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .padding(top = 56.dp)
                .padding(horizontal = PjmSpacing.ScreenGutter),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = stringResource(titleRes),
            color = Color.White,
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(PjmSpacing.Tight))
        Text(
            text = stringResource(hintRes),
            color = Color.White.copy(alpha = 0.65f),
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(PjmSpacing.Section))
        // 打不开时这是唯一能继续的动作，走主操作档。
        PrimaryActionButton(
            text = stringResource(R.string.action_open_with_system),
            onClick = onOpenWithSystemApp,
        )
    }
}

/**
 * 已打开的 PDF。
 *
 * `PdfRenderer` 不是线程安全的，而渲染会被多个页面的 `produceState` 同时触发。
 * 这里把**渲染与关闭都派发到同一条单线程**上：只要它们排在同一条队列里，
 * 就不可能出现「一边 render 一边 close」或两页同时 openPage ——
 * 那两种并发在 PDFium 里是直接 native 崩，不会抛可捕获的异常。
 */
private class PdfDocument(
    private val renderer: PdfRenderer,
) {
    val pageCount: Int = renderer.pageCount

    /** 单线程执行器：既是串行化手段，也是 close 与 render 的排序手段。 */
    private val executor =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "pjm-pdf-render").apply { isDaemon = true }
        }

    /**
     * 把第 [index] 页渲染成位图，宽度按 [targetWidthPx]（上限 [MAX_RENDER_WIDTH]）。
     *
     * 返回 null 表示这一页渲染不出来（索引越界、渲染器已关闭、渲染异常）。
     * 每次都新建位图、不复用缓存：复用会让「上一页的位图还在被绘制」
     * 与「这一页正在写」撞车，表现为花屏或崩溃。
     */
    suspend fun renderPage(
        index: Int,
        targetWidthPx: Int,
    ): Bitmap? =
        withContext(Dispatchers.IO) {
            runCatching {
                executor
                    .submit<Bitmap?> {
                        if (index !in 0 until pageCount) return@submit null
                        runCatching {
                            val page = renderer.openPage(index)
                            try {
                                val width = targetWidthPx.coerceIn(1, MAX_RENDER_WIDTH)
                                // 高度按页面原始宽高比换算；至少 1px，避免极端比例得到 0 高。
                                val height = (width.toFloat() * page.height / page.width).toInt().coerceAtLeast(1)
                                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                                // 位图初始全透明，必须刷白：PDF 的空白区不铺底就是纯黑，
                                // 压在黑底上等于黑底黑字，直接看不见。
                                bitmap.eraseColor(OPAQUE_WHITE_ARGB)
                                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                bitmap
                            } finally {
                                page.close()
                            }
                        }.getOrNull()
                    }.get()
            }.getOrNull()
        }

    /**
     * 关闭渲染器。
     *
     * 把 close 也排进同一条线程队列：它必然排在所有已入队的渲染之后，
     * 因此不会打断正在进行的 render。若执行器已经关闭（重复调用），直接忽略。
     */
    fun close() {
        runCatching {
            executor.execute { runCatching { renderer.close() } }
        }
        runCatching { executor.shutdown() }
    }
}

/** 打开结果。加密与损坏分开，文案与下一步动作都不同。 */
private sealed interface PdfOpenState {
    /** 正在打开 */
    data object Loading : PdfOpenState

    /** 需要密码 */
    data object Encrypted : PdfOpenState

    /** 不是合法 PDF 或文件损坏 */
    data object Failed : PdfOpenState

    /** 打开成功 */
    class Ready(
        val document: PdfDocument,
    ) : PdfOpenState
}

/**
 * 打开 PDF。
 *
 * `PdfRenderer` 在「加密」与「损坏」上抛的是不同异常：加密是 `SecurityException`，
 * 其余（文件不存在、格式不对）多为 `IOException`。区分它们是为了给出不同的下一步。
 *
 * 打开失败时必须把文件描述符关掉：`ParcelFileDescriptor` 泄漏会占住文件句柄，
 * 反复进出最终任何文件都打不开。
 */
private fun openPdf(file: File): PdfOpenState {
    var descriptor: ParcelFileDescriptor? = null
    return try {
        descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        val renderer = PdfRenderer(descriptor)
        if (renderer.pageCount <= 0) {
            renderer.close()
            PdfOpenState.Failed
        } else {
            // 交给 PdfDocument 之后，descriptor 的生命周期跟随 renderer.close()。
            descriptor = null
            PdfOpenState.Ready(PdfDocument(renderer))
        }
    } catch (e: SecurityException) {
        PdfOpenState.Encrypted
    } catch (e: Exception) {
        PdfOpenState.Failed
    } finally {
        runCatching { descriptor?.close() }
    }
}
