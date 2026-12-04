package com.dhhxfggg.pjm.ui.navigation

import androidx.compose.animation.*
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.fillMaxSize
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
import com.dhhxfggg.pjm.ui.screen.DiscoveryScreen
import com.dhhxfggg.pjm.ui.screen.FileViewerScreen
import com.dhhxfggg.pjm.ui.screen.MainScreen
import com.dhhxfggg.pjm.ui.screen.MediaDetailScreen
import com.dhhxfggg.pjm.ui.screen.SettingsScreen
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
    // 旧实现靠 `(pendingRoute as? MutableStateFlow<String?>)` 强转来清空事件。
    // 参数声明是只读 StateFlow，调用方传入只读实现时事件永不清空，
    // 配置变更后 LaunchedEffect 重启会重复跳转到同一页。
    // 改为显式回调：调用方给什么就调什么，不依赖实现类型。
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
    // 给调试版的慢帧统计标注当前页面，日志里能直接看出是哪一屏在掉帧
    LaunchedEffect(currentRoute) { FrameMonitor.currentScreen = currentRoute.orEmpty() }

    val iconPack = rememberIconPack()

    var isDiscoveryFullScreen by remember { mutableStateOf(false) }

    val visibleTabs = remember(hiddenTabIds) { NavTabPolicy.visibleTabs(hiddenTabIds) }
    val visibleRoutes = remember(visibleTabs) { visibleTabs.map { it.route }.toSet() }

    val showBottomBar =
        remember(currentRoute, isDiscoveryFullScreen, visibleRoutes) {
            (currentRoute in visibleRoutes) &&
                !(currentRoute == Screen.Discovery.route && isDiscoveryFullScreen)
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

    val animDuration = 220

    Scaffold(
        bottomBar = {
            if (showBottomBar) {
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
            // 只做位移、不叠加整屏淡入淡出：两层内容同时做 alpha 与位移等于每次跳页多渲染一整屏，
            // 既显得发飘又更容易掉帧。
            enterTransition = {
                slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Left, tween(animDuration, easing = FastOutSlowInEasing))
            },
            exitTransition = {
                slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Left, tween(animDuration, easing = FastOutSlowInEasing))
            },
            popEnterTransition = {
                slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Right, tween(animDuration, easing = FastOutSlowInEasing))
            },
            popExitTransition = {
                slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Right, tween(animDuration, easing = FastOutSlowInEasing))
            },
        ) {
            composable(Screen.Main.route) {
                MainScreen(
                    bottomPadding = innerPadding.calculateBottomPadding(),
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
                    bottomPadding = innerPadding.calculateBottomPadding(),
                    isFullScreen = isDiscoveryFullScreen,
                    onFullScreenChange = { isDiscoveryFullScreen = it },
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
                // 这里原来自己又写了一遍 toLongOrNull，与 SizeFilterRoute 的解析逻辑并存，
                // 两套规则迟早漂移。改用 SizeFilterRoute 的单值解析。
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
