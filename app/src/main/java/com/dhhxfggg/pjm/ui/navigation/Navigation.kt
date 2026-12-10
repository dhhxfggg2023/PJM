package com.dhhxfggg.pjm.ui.navigation

import androidx.compose.animation.*
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.FrameMonitor
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.ui.component.BottomNavBar
import com.dhhxfggg.pjm.ui.screen.AppBackupScreen
import com.dhhxfggg.pjm.ui.screen.CabinetHeatmapScreen
import com.dhhxfggg.pjm.ui.screen.MainScreen
import com.dhhxfggg.pjm.ui.screen.MediaDetailScreen
import com.dhhxfggg.pjm.ui.screen.SettingsScreen
import com.dhhxfggg.pjm.ui.screen.chat.ChatScreen
import com.dhhxfggg.pjm.ui.screen.discovery.DiscoveryScreen
import com.dhhxfggg.pjm.ui.screen.viewer.FileViewerScreen
import com.dhhxfggg.pjm.ui.theme.rememberIconPack

/**
 * 全部导航路由的唯一定义处。
 *
 * route 模板与 createRoute 成对出现，参数在这里统一编码，避免手写路径字符串散落各处。
 * 需要参数的页面用占位符声明模板，再由 createRoute 填入实参。
 */
sealed class Screen(
    val route: String,
) {
    object Main : Screen("main")

    object Discovery : Screen("discovery")

    object Chat : Screen("chat")

    object Settings : Screen("settings")

    object FileViewer : Screen("file_viewer/{category}?sizeMin={sizeMin}&sizeMax={sizeMax}") {
        fun createRoute(category: String) = "file_viewer/${android.net.Uri.encode(category)}"

        /**
         * 带大小区间筛选的文件库路由（热力图里点某一档进入）。
         * 末档没有上限：不传 sizeMax，屏幕侧拿不到就是 null。
         */
        fun createSizeFilterRoute(
            category: String,
            sizeMin: Long,
            sizeMax: Long,
        ): String = SizeFilterRoute.build(android.net.Uri.encode(category), sizeMin, sizeMax)
    }

    object MediaDetail : Screen("media_detail/{relativePath}") {
        fun createRoute(relativePath: String) = "media_detail/${android.net.Uri.encode(relativePath)}"
    }

    /** 入库热力图（首页资源柜占用卡片长按进入） */
    object CabinetHeatmap : Screen("vault_heatmap")

    /** 备份已安装应用：把 APK 提取进资源柜「其他」分类 */
    object AppBackup : Screen("app_backup")
}

/**
 * 把一次导航的目的地渲染成可读的日志标签。
 *
 * 优先用**真实路由**（模板里的占位符已由导航框架替换成实参），
 * 拿不到时才退回模板。模板里带 `{...}` 说明这条日志读的是模板而不是实参，
 * 继续原样打出来只会误导排查（见 [AppNavHost] 里的调用点）。
 *
 * 参数通过 [arg] 取值而不是直接收 `Bundle`：`Bundle` 在纯 JVM 单测里
 * 每个方法都是 `not mocked`（JVM 上没有 Android 实现），
 * 那样这条逻辑就只能靠真机日志验证 —— 而它偏偏是**日志**本身的问题，
 * 犯了错只会让日志更难看，不会有人为它跑一次真机。
 *
 * @param arg 按名取实参；没有这个参数时返回 null
 */
internal fun frameLabelOf(
    route: String?,
    arg: (String) -> String?,
): String {
    val template = route.orEmpty()
    if (template.isEmpty() || !template.contains('{')) {
        // 没有占位符：模板就是实际路由
        return template
    }
    // 用正则把 `{name}` 逐个换成实参。
    // 换不掉（实参缺失，例如可选参数没传）就保留占位符 —— 这也是**真实信息**：
    // 说明这个参数确实没有值，比伪装成一个完整路由更诚实。
    return PLACEHOLDER_PATTERN.replace(template) { match ->
        val key = match.groupValues[1]
        arg(key) ?: match.value
    }
}

/**
 * 路由模板里的 `{name}` 占位符。
 *
 * ### 右花括号也必须转义（真机崩溃换来的）
 * 写成 `\{([A-Za-z0-9_]+)}` 在 **JVM 上完全正常**（单元测试全绿），
 * 但在 Android 上直接 `PatternSyntaxException: Syntax error in regexp pattern near index 18`
 * —— Android 用的是 ICU 正则，孤立的 `}` 被视为非法模式，
 * 而报错发生在 `NavigationKt.<clinit>`，也就是**进程启动时的类初始化**：
 * 结果是应用一打开就闪退，连界面都出不来。
 *
 * 教训：`java.util.regex` 与 `android.icu` 的行为不完全一致，
 * 正则这种「看起来跨平台」的代码，单测通过不代表真机通过。
 */
private val PLACEHOLDER_PATTERN = Regex("""\{([A-Za-z0-9_]+)\}""")

/**
 * 应用导航宿主：装配路由表、底栏可见性与转场动画。
 *
 * @param navController 导航控制器，默认内部新建
 * @param startDestination 起始路由
 * @param pendingRoute 一次性导航事件；由外部（快捷方式、二次分享）投递，消费后置空
 */
@Composable
fun AppNavHost(
    navController: NavHostController = rememberNavController(),
    startDestination: String = Screen.Main.route,
    // singleTask 下 onNewIntent 只会更新 State，而 NavHost 的 startDestination 仅在首次
    // 建图时生效，所以快捷方式、二次分享需要一条「一次性导航事件」通道。
    pendingRoute: kotlinx.coroutines.flow.StateFlow<String?> =
        remember { kotlinx.coroutines.flow.MutableStateFlow(null) },
    // 一次性导航事件的「消费」回调（#134）：
    // 不能靠 `(pendingRoute as? MutableStateFlow<String?>)` 强转来清空事件：
    // 参数声明是只读 StateFlow，调用方传入只读实现时事件永不清空，
    // 配置变更后 LaunchedEffect 重启会重复跳转到同一页。
    // 所以用显式回调：调用方给什么就调什么，不依赖实现类型。
    onPendingRouteConsumed: () -> Unit = {},
    // 被用户收起的页签 id（设置页可改）。传空集合 = 全部显示。
    hiddenTabIds: Set<String> = emptySet(),
) {
    val pending by pendingRoute.collectAsStateWithLifecycle()
    LaunchedEffect(pending) {
        val route = pending ?: return@LaunchedEffect
        navController.navigate(route) { launchSingleTop = true }
        onPendingRouteConsumed()
    }
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route
    // 给调试版的慢帧统计标注当前页面，日志里能直接看出是哪一屏在掉帧。
    //
    // ### 为什么不能直接用 destination.route
    // 它是**路由模板**，带参数的页面会原样留下占位符 ——
    // 日志里因此出现过 `慢帧 file_viewer/{category}?sizeMin={sizeMin}&sizeMax={sizeMax}`。
    // 模板看着像「参数没填」，其实参数是填了的（在 `arguments` 里），
    // 只是这条日志读了错的东西。它还会误导排查：占位符让每一档筛选都变成同一行，
    // 看不出到底是哪个分类在掉帧。
    //
    // 有实参就把参数拼回去，没有就退回模板 —— 日志宁可难看，不能误导。
    LaunchedEffect(navBackStackEntry) {
        val entry = navBackStackEntry ?: return@LaunchedEffect
        // 参数在 `arguments` 里，不在模板里 —— 见 frameLabelOf 的注释。
        FrameMonitor.currentScreen =
            frameLabelOf(entry.destination.route) { key -> entry.arguments?.getString(key) }
    }

    val iconPack = rememberIconPack()

    var isDiscoveryFullScreen by remember { mutableStateOf(false) }

    val visibleTabs = remember(hiddenTabIds) { NavTabPolicy.visibleTabs(hiddenTabIds) }
    val visibleRoutes = remember(visibleTabs) { visibleTabs.map { it.route }.toSet() }

    // 键盘弹起时底栏必须让位。
    //
    // 边到边之后窗口不再被键盘顶小，底部那条页签栏就正好落在输入行与键盘之间 ——
    // 用户看到的是「输入框和键盘中间隔着一整个底栏」，也就是那条报了很久的白带。
    // 聊天时不需要页签栏（要换页先收起键盘），把它撤掉，输入行直接压在键盘上沿。
    val imeVisible = WindowInsets.isImeVisible

    val showBottomBar =
        remember(currentRoute, isDiscoveryFullScreen, visibleRoutes, imeVisible) {
            (currentRoute in visibleRoutes) &&
                !(currentRoute == Screen.Discovery.route && isDiscoveryFullScreen) &&
                !imeVisible
        }

    // 当前页被收起时回落到主页：否则这一页会变成「没有入口的孤岛」，
    // 底栏上没有它、返回键又退到别处，用户会以为应用坏了。
    LaunchedEffect(currentRoute, hiddenTabIds) {
        val fallback = NavTabPolicy.fallbackRoute(currentRoute, hiddenTabIds)
        if (fallback != null) {
            navController.navigate(fallback) {
                popUpTo(navController.graph.startDestinationId) { inclusive = false }
                launchSingleTop = true
            }
        }
    }

    val animDuration = ANIM_DURATION

    Scaffold(
        bottomBar = {
            AnimatedVisibility(
                visible = showBottomBar,
                enter = slideInVertically(initialOffsetY = { it }) + fadeIn(animationSpec = tween(animDuration)),
                exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(animationSpec = tween(animDuration)),
            ) {
                BottomNavBar(
                    navController = navController,
                    iconPack = iconPack,
                    visibleTabs = visibleTabs,
                )
            }
        },
        containerColor = Color.Transparent,
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = startDestination,
            modifier = Modifier.fillMaxSize(),
            // 切平级 Tab 时采用淡入淡出与微缩放，切二级页面时使用层级推入/推引。
            enterTransition = {
                val isTabToTab = initialState.destination.route in visibleRoutes && targetState.destination.route in visibleRoutes
                if (isTabToTab) {
                    fadeIn(animationSpec = tween(220)) + scaleIn(initialScale = 0.96f, animationSpec = tween(220))
                } else {
                    slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Left, tween(animDuration, easing = FastOutSlowInEasing))
                }
            },
            exitTransition = {
                val isTabToTab = initialState.destination.route in visibleRoutes && targetState.destination.route in visibleRoutes
                if (isTabToTab) {
                    fadeOut(animationSpec = tween(220)) + scaleOut(targetScale = 0.96f, animationSpec = tween(220))
                } else {
                    slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Left, tween(animDuration, easing = FastOutSlowInEasing))
                }
            },
            popEnterTransition = {
                val isTabToTab = initialState.destination.route in visibleRoutes && targetState.destination.route in visibleRoutes
                if (isTabToTab) {
                    fadeIn(animationSpec = tween(220)) + scaleIn(initialScale = 0.96f, animationSpec = tween(220))
                } else {
                    slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Right, tween(animDuration, easing = FastOutSlowInEasing))
                }
            },
            popExitTransition = {
                val isTabToTab = initialState.destination.route in visibleRoutes && targetState.destination.route in visibleRoutes
                if (isTabToTab) {
                    fadeOut(animationSpec = tween(220)) + scaleOut(targetScale = 0.96f, animationSpec = tween(220))
                } else {
                    slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Right, tween(animDuration, easing = FastOutSlowInEasing))
                }
            },
        ) {
            composable(Screen.Main.route) {
                MainScreen(
                    onNavigateToCategory = { category ->
                        navController.navigate(Screen.FileViewer.createRoute(category))
                    },
                    onOpenHeatmap = { navController.navigate(Screen.CabinetHeatmap.route) },
                )
            }
            composable(Screen.CabinetHeatmap.route) {
                // 点大小分布里的某一档 → 打开「文件库」并只显示该区间（视图与功能完全复用）
                CabinetHeatmapScreen(
                    onBack = { navController.popBackStack() },
                    bottomPadding = innerPadding.calculateBottomPadding(),
                    onOpenSizeFilter = { category, minSize, maxSize ->
                        navController.navigate(Screen.FileViewer.createSizeFilterRoute(category, minSize, maxSize))
                    },
                )
            }
            composable(Screen.Discovery.route) {
                DiscoveryScreen(
                    navController = navController,
                    // 与聊天页同理：全屏时底栏不画了，这份留白也要归零，
                    // 否则底部会空出一条与底栏等高的空白。
                    bottomPadding = if (isDiscoveryFullScreen) 0.dp else innerPadding.calculateBottomPadding(),
                    isFullScreen = isDiscoveryFullScreen,
                    onFullScreenChange = { isDiscoveryFullScreen = it },
                )
            }
            composable(Screen.Chat.route) {
                ChatScreen(
                    bottomPadding = innerPadding.calculateBottomPadding(),
                    onOpenSettings = { navController.navigate(Screen.Settings.route) },
                )
            }
            composable(Screen.Settings.route) {
                SettingsScreen(
                    onBack = { navController.popBackStack() },
                    bottomPadding = innerPadding.calculateBottomPadding(),
                    onOpenAppBackup = { navController.navigate(Screen.AppBackup.route) },
                )
            }
            composable(Screen.AppBackup.route) {
                AppBackupScreen(
                    onBack = { navController.popBackStack() },
                    // 独立全屏路由：底栏在非主路由/发现/设置时是隐藏的，这里传 0 避免底部多出一块空白
                    bottomPadding = 0.dp,
                )
            }
            composable(
                route = Screen.FileViewer.route,
                arguments =
                    listOf(
                        navArgument("category") { type = NavType.StringType },
                        // 大小区间是可选的：普通进入时不带参数，值为 null
                        navArgument("sizeMin") {
                            type = NavType.StringType
                            nullable = true
                            defaultValue = null
                        },
                        navArgument("sizeMax") {
                            type = NavType.StringType
                            nullable = true
                            defaultValue = null
                        },
                    ),
            ) { backStackEntry ->
                // 参数缺失/非法时**如实提示并回退**，而不是静默打开一个空页面（#135）：
                // 深链接或外部 Intent 带坏参数时，用户会看到一个内容为空却看似正常的页面。
                val rawCategory = backStackEntry.arguments?.getString("category")
                val category = rawCategory?.takeIf { it.isNotBlank() }
                if (category == null) {
                    PjmLogger.w("Navigation", "文件库路由缺少分类参数，回退到「其他」")
                }
                val effectiveCategory = category ?: CabinetManager.CAT_OTHERS
                // 解析复用 SizeFilterRoute（#137）：
                // 自己再写一遍 toLongOrNull 会与 SizeFilterRoute 的解析逻辑并存，
                // 两套规则迟早漂移。所以统一用 SizeFilterRoute 的单值解析。
                val sizeMin = SizeFilterRoute.parseSizeValue(backStackEntry.arguments?.getString("sizeMin"))
                val sizeMax = SizeFilterRoute.parseSizeValue(backStackEntry.arguments?.getString("sizeMax"))
                FileViewerScreen(
                    category = effectiveCategory,
                    sizeMin = sizeMin,
                    sizeMax = sizeMax,
                    // 只有带筛选进来时才显示「清除筛选」，点它回上一个页面
                    onClearSizeFilter =
                        if (sizeMin != null || sizeMax != null) {
                            { navController.popBackStack() }
                        } else {
                            null
                        },
                    onBack = { navController.popBackStack() },
                    bottomPadding = innerPadding.calculateBottomPadding(),
                    onNavigateToMediaDetail = { path -> navController.navigate(Screen.MediaDetail.createRoute(path)) },
                )
            }
            composable(
                route = Screen.MediaDetail.route,
                arguments = listOf(navArgument("relativePath") { type = NavType.StringType }),
                // 打开一个文件是「点进去看」而不是「翻到下一页」：
                // 用左右位移会让它和页签切换、分类跳转看起来是同一类动作，
                // 而它实际是**从列表里展开一个内容**。这里改成轻微放大 + 淡入，
                // 返回时对称收回 —— 与图片浏览器、播放器那种「内容浮现」的观感一致。
                //
                // 缩放只到 0.94：再小会像「整页缩小」（Material 默认 predictive back
                // 的 0.7 就明显过头，看起来像界面在塌缩）。
                enterTransition = {
                    fadeIn(tween(FILE_OPEN_DURATION, easing = FastOutSlowInEasing)) +
                        scaleIn(
                            initialScale = 0.94f,
                            animationSpec = tween(FILE_OPEN_DURATION, easing = FastOutSlowInEasing),
                        )
                },
                exitTransition = { fadeOut(tween(FILE_OPEN_DURATION, easing = FastOutSlowInEasing)) },
                popEnterTransition = { fadeIn(tween(FILE_OPEN_DURATION, easing = FastOutSlowInEasing)) },
                popExitTransition = {
                    fadeOut(tween(FILE_OPEN_DURATION, easing = FastOutSlowInEasing)) +
                        scaleOut(
                            targetScale = 0.94f,
                            animationSpec = tween(FILE_OPEN_DURATION, easing = FastOutSlowInEasing),
                        )
                },
            ) { backStackEntry ->
                val relativePath = backStackEntry.arguments?.getString("relativePath") ?: ""
                MediaDetailScreen(
                    relativePath = relativePath,
                    onBack = { navController.popBackStack() },
                )
            }
        }
    }
}

/**
 * 页签/页面之间左右滑动的时长。
 *
 * 只做位移、不叠加整屏淡入淡出：两层内容同时做 alpha 与位移等于每次跳页
 * 多渲染一整屏，既显得发飘又更容易掉帧。
 */
private const val ANIM_DURATION = 220

/**
 * 打开文件时的转场时长。
 *
 * 比页签切换的 [ANIM_DURATION] 略长：打开文件是一次**有内容成本**的跳转
 * （要读文件、解码、起播放器），转场太快会让首帧的空白被看得一清二楚；
 * 但也不能长到像在等加载。240ms 是「看得出是打开、又不会等」的位置。
 */
private const val FILE_OPEN_DURATION = 240
