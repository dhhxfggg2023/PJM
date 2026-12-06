package com.dhhxfggg.pjm

import android.os.Build
import com.dhhxfggg.pjm.ui.theme.shouldUseDynamicColor
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 动态取色的能力判断契约。
 *
 * ### 为什么这条要有测试
 * 「动态取色到底该不该生效」是个纯判断，但它决定整个应用的配色来源。
 * 判错的表现有两种，都不容易发现：
 * - **低于 Android 12 却用了动态取色** → `dynamic*ColorScheme` 没有数据源，
 *   在部分 ROM 上会直接抛异常或退化成全黑；
 * - **用户明确关掉了却还在用** → 开关成了摆设。
 *
 * ### 这条测试**管不到**的部分（写在注释里，避免误以为覆盖完整）
 * 系统有 API 不等于壁纸真的提供了色板。Android 没有公开接口能查询
 * 「本机是否已从壁纸提取出配色」，所以下列情况无法在代码里识别：
 * 壁纸从未设置、设备镜像不含 ThemePicker（部分 Google APIs 模拟器）、
 * 壁纸本身是无彩色。
 * 那些情况下 `dynamicLightColorScheme()` 返回 Material 默认色板（偏紫），
 * 表现为「开了动态取色但配色不像壁纸」—— 这是**环境事实，不是代码缺陷**，
 * 只能在真机上设过壁纸后验证。
 */
class ThemeDynamicColorTest {
    @Test
    fun `Android 12 及以上且开关打开时使用动态取色`() {
        assertTrue(shouldUseDynamicColor(enabled = true, sdkInt = Build.VERSION_CODES.S))
        assertTrue(shouldUseDynamicColor(enabled = true, sdkInt = Build.VERSION_CODES.TIRAMISU))
        assertTrue(shouldUseDynamicColor(enabled = true, sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE))
    }

    @Test
    fun `低于 Android 12 必须降级到内置配色`() {
        // API 31 是 dynamic*ColorScheme 可用性的下限
        assertFalse(shouldUseDynamicColor(enabled = true, sdkInt = Build.VERSION_CODES.R))
        assertFalse(shouldUseDynamicColor(enabled = true, sdkInt = Build.VERSION_CODES.Q))
        assertFalse(shouldUseDynamicColor(enabled = true, sdkInt = Build.VERSION_CODES.N))
    }

    @Test
    fun `用户关闭开关后即使系统支持也不用动态取色`() {
        assertFalse(shouldUseDynamicColor(enabled = false, sdkInt = Build.VERSION_CODES.S))
        assertFalse(shouldUseDynamicColor(enabled = false, sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE))
    }
}
