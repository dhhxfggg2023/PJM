package com.dhhxfggg.pjm.ui.theme

import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.remember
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
import com.dhhxfggg.pjm.domain.util.AppLocale
import com.dhhxfggg.pjm.domain.util.PjmLogger

/** 应用设置层的明暗主题，不受聊天附件查看器等局部 MaterialTheme(DarkColorScheme) 覆盖影响 */
internal val LocalAppDarkTheme = compositionLocalOf { false }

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
 * 生成整套字阶（只定义字号/字重/行高，**不写死 color**）。
 *
 * ### 为什么 TextStyle 里绝不写死 color
 * 曾经这里给每个 TextStyle 都填了 color = onBackground，结果按钮、FilterChip 等
 * 靠 LocalContentColor 传递前景色的容器全部失效：Text 优先读 style.color，
 * 把 Button 传进来的白色 onPrimary 覆盖成深色 onBackground，渲染成「深蓝底 + 深黑字」。
 * 现在统一不写 color，由 PJMTheme 在根部提供 LocalContentColor = onBackground 给普通正文兜底，
 * 彩色容器（Button / FilterChip / Surface）则自然用各自的 contentColor。
 */
internal fun pjmTypography(
    @Suppress("UNUSED_PARAMETER") textColor: Color,
) = Typography(
    headlineLarge = TextStyle(fontWeight = FontWeight.Bold, fontSize = 30.sp, lineHeight = 38.sp),
    headlineMedium = TextStyle(fontWeight = FontWeight.Bold, fontSize = 26.sp, lineHeight = 34.sp),
    headlineSmall = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 22.sp, lineHeight = 30.sp),
    titleLarge = TextStyle(fontWeight = FontWeight.Bold, fontSize = 20.sp, lineHeight = 26.sp),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp),
    titleSmall = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 20.sp),
    bodyLarge = TextStyle(fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 16.sp),
    labelLarge = TextStyle(fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 20.sp),
    labelMedium = TextStyle(fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp),
    labelSmall = TextStyle(fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 14.sp),
)

/**
 * 应用主题根节点：解析明暗模式、字阶、圆角与全局 UI 缩放。
 *
 * 状态栏设为透明并让图标明暗跟随主题，避免深色模式下状态栏图标不可见。
 *
 * ### 为什么没有动态取色
 * 配色只有一个来源：本文件的 [LightColorScheme] / [DarkColorScheme]。
 * 动态取色会让界面配色不再来自项目色板，而本项目所有对比度修正
 * （主按钮渐变、控件边界档、禁用态文字）都是按那套色值实测出来的 ——
 * 换成系统派生色后那些结论全部失效，表现是「同一条按钮，换台设备就变成浅底浅字」。
 *
 * @param settings 用户设置，决定明暗模式与缩放比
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

    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme

    val textColor = colorScheme.onBackground
    val typography = remember(textColor) { pjmTypography(textColor) }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            // 宿主不一定是 Activity（ComposeView 嵌 Dialog/Service、@Preview）：
            // 硬转 Activity 会直接 ClassCastException（#129）。取不到就跳过。
            val activity = view.context as? Activity ?: return@SideEffect
            val window = activity.window
            // 不再设 statusBarColor（#130）：Android 15（targetSdk 35）起强制 edge-to-edge，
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

    CompositionLocalProvider(
        LocalDensity provides customDensity,
        LocalChatFontScale provides resolveChatFontScale(settings.aiFontScale),
        LocalAppDarkTheme provides darkTheme,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = typography,
            shapes = PjmShapes,
        ) {
            // 根部给普通 Text 提供 onBackground 作为默认字色；Button / FilterChip 内部会用自己的 contentColor 覆盖它。
            CompositionLocalProvider(LocalContentColor provides colorScheme.onBackground) {
                content()
            }
        }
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
    // 低版本（API 32-）没有系统 LocaleManager，靠包一层 Context 让资源按应用语言加载；
    // API 33+ 由系统接管（会重建 Activity），这里返回原 Context，避免双重配置。
    // key 保证切换语言后重新取 Context，stringResource 等重新读资源。
    val localizedContext =
        key(settings.appLanguage) {
            AppLocale.withAppLocale(context, settings.appLanguage)
        }
    CompositionLocalProvider(LocalContext provides localizedContext) {
        PJMTheme(settings = settings) {
            Box(modifier = Modifier.fillMaxSize()) {
                PjmBackgroundBackdrop(settings)
                content()
            }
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
