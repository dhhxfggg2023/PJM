package com.dhhxfggg.pjm.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.dhhxfggg.pjm.data.model.Settings
import com.dhhxfggg.pjm.domain.util.PjmLogger

/**
 * 浅色配色方案：晴空蓝主色、青绿次级强调、萌粉三级点缀。
 *
 * 所有 Material3 色槽都显式赋值 —— 留空的槽会回落到 Material 自带的
 * 紫罗兰默认值，与整体色调冲突。具体色值见 Color.kt。
 */
internal val LightColorScheme =
    lightColorScheme(
        primary = PrimaryLight,
        onPrimary = OnPrimaryLight,
        primaryContainer = PrimaryContainerLight,
        onPrimaryContainer = OnPrimaryContainerLight,
        secondary = SecondaryLight,
        onSecondary = OnSecondaryLight,
        secondaryContainer = SecondaryContainerLight,
        onSecondaryContainer = OnSecondaryContainerLight,
        tertiary = TertiaryLight,
        onTertiary = OnTertiaryLight,
        tertiaryContainer = TertiaryContainerLight,
        onTertiaryContainer = OnTertiaryContainerLight,
        background = BackgroundLight,
        onBackground = OnBackgroundLight,
        surface = SurfaceLight,
        onSurface = OnSurfaceLight,
        surfaceVariant = SurfaceVariantLight,
        onSurfaceVariant = OnSurfaceVariantLight,
        outline = OutlineLight,
        outlineVariant = OutlineVariantLight,
        error = ErrorLight,
        onError = OnErrorLight,
        errorContainer = ErrorContainerLight,
        onErrorContainer = OnErrorContainerLight,
        inverseSurface = InverseSurfaceLight,
        inverseOnSurface = InverseOnSurfaceLight,
        inversePrimary = InversePrimaryLight,
        surfaceContainerLowest = SurfaceContainerLowestLight,
        surfaceContainerLow = SurfaceContainerLowLight,
        surfaceContainer = SurfaceContainerLight,
        surfaceContainerHigh = SurfaceContainerHighLight,
        surfaceContainerHighest = SurfaceContainerHighestLight,
    )

/**
 * 深色配色方案：深蓝夜空底 + 提亮后的同族主色。
 * 与浅色方案一致，铺满全部色槽，不依赖 Material 默认值。
 */
internal val DarkColorScheme =
    darkColorScheme(
        primary = PrimaryDark,
        onPrimary = OnPrimaryDark,
        primaryContainer = PrimaryContainerDark,
        onPrimaryContainer = OnPrimaryContainerDark,
        secondary = SecondaryDark,
        onSecondary = OnSecondaryDark,
        secondaryContainer = SecondaryContainerDark,
        onSecondaryContainer = OnSecondaryContainerDark,
        tertiary = TertiaryDark,
        onTertiary = OnTertiaryDark,
        tertiaryContainer = TertiaryContainerDark,
        onTertiaryContainer = OnTertiaryContainerDark,
        background = BackgroundDark,
        onBackground = OnBackgroundDark,
        surface = SurfaceDark,
        onSurface = OnSurfaceDark,
        surfaceVariant = SurfaceVariantDark,
        onSurfaceVariant = OnSurfaceVariantDark,
        outline = OutlineDark,
        outlineVariant = OutlineVariantDark,
        error = ErrorDark,
        onError = OnErrorDark,
        errorContainer = ErrorContainerDark,
        onErrorContainer = OnErrorContainerDark,
        inverseSurface = InverseSurfaceDark,
        inverseOnSurface = InverseOnSurfaceDark,
        inversePrimary = InversePrimaryDark,
        surfaceContainerLowest = SurfaceContainerLowestDark,
        surfaceContainerLow = SurfaceContainerLowDark,
        surfaceContainer = SurfaceContainerDark,
        surfaceContainerHigh = SurfaceContainerHighDark,
        surfaceContainerHighest = SurfaceContainerHighestDark,
    )

/**
 * 全局圆角梯度。整体偏圆润：卡片、弹窗、按钮共用同一套梯度，
 * 不同组件叠加时圆角才保持视觉一致。
 */
private val PjmShapes =
    Shapes(
        extraSmall = RoundedCornerShape(12.dp),
        small = RoundedCornerShape(16.dp),
        medium = RoundedCornerShape(24.dp),
        large = RoundedCornerShape(32.dp),
        extraLarge = RoundedCornerShape(42.dp),
    )

/**
 * 按当前文字颜色生成整套字阶。
 *
 * 文字颜色必须随配色走：动态取色时背景色由系统决定，若沿用固定的
 * onSurface 可能出现浅底浅字，所以这里把 [textColor] 注入每一种 [TextStyle]。
 *
 * @param textColor 正文颜色，调用方通常传 colorScheme.onBackground
 */
internal fun pjmTypography(textColor: Color) =
    Typography(
        headlineLarge = TextStyle(fontWeight = FontWeight.Bold, fontSize = 30.sp, lineHeight = 38.sp, color = textColor),
        headlineMedium = TextStyle(fontWeight = FontWeight.Bold, fontSize = 26.sp, lineHeight = 34.sp, color = textColor),
        headlineSmall = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 22.sp, lineHeight = 30.sp, color = textColor),
        titleLarge = TextStyle(fontWeight = FontWeight.Bold, fontSize = 20.sp, lineHeight = 26.sp, color = textColor),
        titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp, color = textColor),
        titleSmall = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 20.sp, color = textColor),
        bodyLarge = TextStyle(fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 24.sp, color = textColor),
        bodyMedium = TextStyle(fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp, color = textColor),
        bodySmall = TextStyle(fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 16.sp, color = textColor),
        labelLarge = TextStyle(fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 20.sp, color = textColor),
        labelMedium = TextStyle(fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp, color = textColor),
        labelSmall = TextStyle(fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 14.sp, color = textColor),
    )

/**
 * 是否应该用系统壁纸派生的动态配色。
 *
 * ### 为什么单独抽出来
 * 这是「动态取色」唯一的能力判断，但原先内联在 [PJMTheme] 里，无法单测。
 * 抽出来后可以锁住两条真实约束：
 * - 低于 Android 12（API 31）**必须降级** —— 那里没有 `dynamic*ColorScheme` 的数据源；
 * - 用户关掉开关后，即使系统支持也不能用。
 *
 * ### 这条判断管不了的事
 * 系统**有 API 不代表壁纸真的提供了色板**。Android 没有公开接口能查询
 * 「本机是否已从壁纸提取出配色」，所以无法在这里识别以下情况：
 * 壁纸从未设置过、设备镜像不含 ThemePicker（部分 Google APIs 模拟器如此）、
 * 用户壁纸本身是纯色/无彩色。
 * 那些情况下 `dynamicLightColorScheme()` 会返回 Material 的默认色板（偏紫），
 * 于是「开了动态取色但配色不像壁纸」是**环境事实，不是代码缺陷**。
 *
 * @param enabled 用户设置里是否开启了动态取色
 * @param sdkInt 当前系统 API 级别
 */
internal fun shouldUseDynamicColor(
    enabled: Boolean,
    sdkInt: Int,
): Boolean = enabled && sdkInt >= Build.VERSION_CODES.S

/**
 * 应用主题根节点：解析明暗模式、动态取色、字阶、圆角与全局 UI 缩放。
 *
 * 状态栏设为透明并让图标明暗跟随主题，避免深色模式下状态栏图标不可见。
 *
 * @param settings 用户设置，决定明暗模式、动态取色与缩放比
 * @param content 主题作用域内的界面内容
 */
@Composable
fun PJMTheme(
    settings: Settings.AppSettings,
    content: @Composable () -> Unit,
) {
    val darkTheme =
        when (settings.theme) {
            "dark" -> true
            "light" -> false
            else -> isSystemInDarkTheme()
        }

    val context = LocalContext.current
    // 动态取色要求 Android 12+ 且用户显式开启，否则回落到内置配色。
    //
    // 这里的版本判断**必须内联写在调用点**，不能先存进布尔变量：
    // lint 的 NewApi 检查靠数据流推断，中间隔一层变量（哪怕只是 `val x = SDK_INT >= S`）
    // 就推不出来，会把 dynamic*ColorScheme 报成「低于 minSdk 24 调用 API 31」。
    // [shouldUseDynamicColor] 保留给单测锁契约，两处都判、互不替代。
    val colorScheme =
        when {
            settings.isDynamicColorEnabled &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                darkTheme -> dynamicDarkColorScheme(context)
            settings.isDynamicColorEnabled &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                !darkTheme -> dynamicLightColorScheme(context)
            darkTheme -> DarkColorScheme
            else -> LightColorScheme
        }

    val textColor = colorScheme.onBackground
    val typography = pjmTypography(textColor)

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            // 宿主不一定是 Activity（ComposeView 嵌 Dialog/Service、@Preview）：
            // 硬转 Activity 会直接 ClassCastException（#129）。取不到就跳过。
            val activity = view.context as? Activity ?: return@SideEffect
            val window = activity.window
            // 不再设 statusBarColor（#130）：targetSdk 35 强制 edge-to-edge，
            // 这一行早已无效，留着会误导后来人以为状态栏靠它透明。
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !darkTheme
            // 导航栏图标也要跟随主题（#131）：
            // 深色主题下三键导航栏图标仍是深色，压在深色底上几乎看不见。
            controller.isAppearanceLightNavigationBars = !darkTheme
        }
    }

    // 缩放比必须夹在合法区间（#132）：偏好值被写成 0 或负数时 Density 非法，
    // 布局会除零崩溃。滑杆 UI 的边界拦不住手改的偏好文件。
    val uiScale = settings.globalUiScale.coerceIn(0.5f, 3.0f)
    val customDensity =
        Density(
            density = LocalDensity.current.density * uiScale,
            fontScale = LocalDensity.current.fontScale,
        )

    CompositionLocalProvider(LocalDensity provides customDensity) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = typography,
            shapes = PjmShapes,
            content = content,
        )
    }
}

/**
 * 带自定义背景壁纸的应用主题：在 [PJMTheme] 之上叠一层背景图。
 *
 * @param settings 用户设置，除主题外还提供壁纸 Uri 与透明度
 * @param content 界面内容
 */
@Composable
fun AppTheme(
    settings: Settings.AppSettings,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    PJMTheme(settings = settings) {
        Box(modifier = Modifier.fillMaxSize()) {
            PjmBackgroundBackdrop(settings)
            content()
        }
    }
}

/**
 * 应用背景：底色 + 自定义壁纸 + 透明度遮罩。
 *
 * 独立成组件是为了让铺满全屏的二级页面层也能复用：二级页面若只画纯色底，
 * 用户自定义的壁纸就会被盖成纯白/纯黑。
 *
 * @param settings 用户设置，提供壁纸 Uri、开关与透明度
 * @param modifier 施加于最外层容器的修饰符
 */
@Composable
fun PjmBackgroundBackdrop(
    settings: Settings.AppSettings,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val isDark =
        when (settings.theme) {
            "dark" -> true
            "light" -> false
            else -> isSystemInDarkTheme()
        }
    val baseColor = if (isDark) Color.Black else Color.White

    Box(modifier = modifier.fillMaxSize().background(baseColor)) {
        val bgRequest =
            remember(settings.customBackgroundUri, settings.isCustomBackgroundEnabled) {
                if (settings.isCustomBackgroundEnabled && !settings.customBackgroundUri.isNullOrEmpty()) {
                    ImageRequest
                        .Builder(context)
                        .data(settings.customBackgroundUri)
                        .crossfade(true)
                        .build()
                } else {
                    null
                }
            }

        if (bgRequest != null) {
            AsyncImage(
                model = bgRequest,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                onState = { state ->
                    if (state is AsyncImagePainter.State.Error) {
                        PjmLogger.e("AppTheme", "Background image load failed: ${state.result.throwable.message}")
                    }
                },
            )

            // backgroundOpacity 描述的是壁纸可见度：1.0 完全露出原图，
            // 0.0 全被底色遮住，因此遮罩透明度取其补值。
            val overlayAlpha = (1f - settings.backgroundOpacity.coerceIn(0f, 1f))
            if (overlayAlpha > 0f) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .background(baseColor.copy(alpha = overlayAlpha)),
                )
            }
        }
    }
}
