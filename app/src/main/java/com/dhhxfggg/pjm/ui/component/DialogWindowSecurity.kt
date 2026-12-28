package com.dhhxfggg.pjm.ui.component

import android.os.Build
import android.view.Window
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/** 弹窗 Window 目标属性快照：窗口标志位与磨砂半径（px）。 */
internal data class DialogWindowSpec(
    val flags: Int,
    val blurRadius: Int,
)

private const val BLUR_RADIUS_PX = 80

/**
 * 计算弹窗 Window 在指定前后台状态下应应用的标志位与磨砂半径：
 * 前台清 [WindowManager.LayoutParams.FLAG_SECURE] 并保留磨砂，后台加 FLAG_SECURE 并撤掉磨砂。
 */
internal fun dialogWindowSpec(
    currentFlags: Int,
    isBackground: Boolean,
    enableBlur: Boolean,
    sdkInt: Int,
): DialogWindowSpec {
    val blur = enableBlur && !isBackground && sdkInt >= Build.VERSION_CODES.S
    var flags =
        if (isBackground) {
            currentFlags or WindowManager.LayoutParams.FLAG_SECURE
        } else {
            currentFlags and WindowManager.LayoutParams.FLAG_SECURE.inv()
        }
    flags =
        if (blur) {
            flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
        } else {
            flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND.inv()
        }
    return DialogWindowSpec(flags = flags, blurRadius = if (blur) BLUR_RADIUS_PX else 0)
}

/**
 * 让 Dialog 独立 Window 随宿主生命周期同步 FLAG_SECURE 与磨砂：
 * 前台清 FLAG_SECURE、按需开磨砂（保留截图与前台磨砂）；ON_PAUSE 或初始非 RESUMED 时加 FLAG_SECURE 并临时撤磨砂。
 */
@Composable
internal fun DialogWindowSecurityEffect(
    window: Window?,
    enableBlur: Boolean = false,
) {
    if (window == null) return
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(window, lifecycle, enableBlur) {
        val sdkInt = Build.VERSION.SDK_INT
        val applySpec: (Boolean, Boolean) -> Unit = { isBackground, blurEnabled ->
            val spec = dialogWindowSpec(window.attributes.flags, isBackground, blurEnabled, sdkInt)
            val attrs = window.attributes
            attrs.flags = spec.flags
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                attrs.blurBehindRadius = spec.blurRadius
            }
            window.setAttributes(attrs)
        }
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_PAUSE -> applySpec(true, enableBlur)
                    Lifecycle.Event.ON_RESUME -> applySpec(false, enableBlur)
                    else -> Unit
                }
            }
        lifecycle.addObserver(observer)
        applySpec(!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED), enableBlur)
        onDispose {
            lifecycle.removeObserver(observer)
            applySpec(false, false)
        }
    }
}
