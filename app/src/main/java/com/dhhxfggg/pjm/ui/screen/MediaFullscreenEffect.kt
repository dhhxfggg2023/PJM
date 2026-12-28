package com.dhhxfggg.pjm.ui.screen

import android.app.Activity
import android.content.pm.ActivityInfo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

/**
 * Android 16（targetSdk 36）大屏方向策略。
 *
 * 官方行为：targetSdk ≥ 36 时，最小宽度 ≥ 600dp 的大屏会忽略 requestedOrientation、
 * screenOrientation 等方向限制。手机等紧凑屏（sw < 600dp）仍可请求横屏进入沉浸观看，
 * 但平板/折叠屏展开态这类大屏不允许再「锁死」方向 —— 全屏只负责收起系统栏，
 * 画面方向交给系统与用户。
 */
object FullscreenOrientationPolicy {
    /** Android 16 ignores orientation restrictions on displays whose smallest width >= 600dp. */
    const val LARGE_SCREEN_MIN_WIDTH_DP: Int = 600

    /** 是否应请求横屏锁定：仅当最小屏幕宽度小于 600dp 时；未知宽度时不锁屏（保守）。 */
    fun shouldLockLandscape(smallestScreenWidthDp: Int): Boolean = smallestScreenWidthDp in 1 until LARGE_SCREEN_MIN_WIDTH_DP
}

/**
 * 全屏媒体入口共用的系统栏与方向副作用。
 *
 * [active] 为 true 表示当前处于全屏：紧凑屏请求 [ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE]，
 * 大屏不写方向（保持自适应），两边都隐藏系统栏并采用滑动临时显示。
 * 退出全屏或离开组合时恢复系统栏，并把方向还原为 [ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED]。
 *
 * @param sensorLandscape 为 true 时紧凑屏锁定横向（竖屏进入播放页退出全屏后保持原方向）；
 *   发现页长期是全屏入口，传 false 使用固定横屏锁。两者都是「进入全屏才锁定」，退出即还原。
 */
@Composable
internal fun MediaFullscreenEffect(
    active: Boolean,
    sensorLandscape: Boolean = false,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val smallestWidthDp = LocalConfiguration.current.smallestScreenWidthDp
    // 退出动作每次重组都读最新值：external 跳走/unmount 时用当前策略还原，而不是受 effect key 影响。
    val shouldLock = remember(smallestWidthDp) { FullscreenOrientationPolicy.shouldLockLandscape(smallestWidthDp) }

    val window = (view.context as? Activity)?.window
    val controller = remember(window) { window?.let { WindowCompat.getInsetsController(it, it.decorView) } }

    LaunchedEffect(active, shouldLock, sensorLandscape) {
        val activity = context as? Activity ?: return@LaunchedEffect
        if (active) {
            if (shouldLock) {
                activity.requestedOrientation =
                    if (sensorLandscape) {
                        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    } else {
                        ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                    }
            } else {
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
            controller?.systemBarsBehavior =
                androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller?.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            controller?.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            val activity = context as? Activity
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            controller?.show(WindowInsetsCompat.Type.systemBars())
        }
    }
}
