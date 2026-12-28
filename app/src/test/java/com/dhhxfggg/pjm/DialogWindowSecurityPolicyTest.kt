package com.dhhxfggg.pjm

import android.view.WindowManager
import com.dhhxfggg.pjm.ui.component.dialogWindowSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DialogWindowSecurityPolicyTest {
    private val secureFlag = WindowManager.LayoutParams.FLAG_SECURE
    private val blurFlag = WindowManager.LayoutParams.FLAG_BLUR_BEHIND
    private val dimFlag = WindowManager.LayoutParams.FLAG_DIM_BEHIND

    @Test
    fun foregroundClearsSecureAndKeepsBlurOnSAndAbove() {
        val spec = dialogWindowSpec(currentFlags = secureFlag or dimFlag, isBackground = false, enableBlur = true, sdkInt = 34)
        assertTrue("前台必须清 FLAG_SECURE 以保留截图能力", spec.flags and secureFlag == 0)
        assertTrue("前台 API 31+ 磨砂弹窗应保留 FLAG_BLUR_BEHIND", spec.flags and blurFlag != 0)
        assertEquals(80, spec.blurRadius)
        assertTrue("无关窗口标志必须保留", spec.flags and dimFlag != 0)
    }

    @Test
    fun foregroundNonBlurClearsBothSecureAndBlur() {
        val spec = dialogWindowSpec(currentFlags = secureFlag or blurFlag, isBackground = false, enableBlur = false, sdkInt = 34)
        assertTrue(spec.flags and secureFlag == 0)
        assertTrue(spec.flags and blurFlag == 0)
        assertEquals(0, spec.blurRadius)
    }

    @Test
    fun backgroundAddsSecureAndDropsBlurEvenWhenBlurEnabled() {
        val spec = dialogWindowSpec(currentFlags = dimFlag or blurFlag, isBackground = true, enableBlur = true, sdkInt = 34)
        assertTrue("后台必须加 FLAG_SECURE 防最近任务快照泄露", spec.flags and secureFlag != 0)
        assertTrue("后台必须临时撤掉 FLAG_BLUR_BEHIND", spec.flags and blurFlag == 0)
        assertEquals(0, spec.blurRadius)
        assertTrue(spec.flags and dimFlag != 0)
    }

    @Test
    fun backgroundAddsSecureOnPreSWithoutBlurFlag() {
        val foreground = dialogWindowSpec(currentFlags = 0, isBackground = false, enableBlur = true, sdkInt = 30)
        assertTrue("非 S 版本前台不能加 FLAG_BLUR_BEHIND", foreground.flags and blurFlag == 0)
        assertEquals(0, foreground.blurRadius)

        val background = dialogWindowSpec(currentFlags = 0, isBackground = true, enableBlur = true, sdkInt = 30)
        assertTrue("非 S 版本后台仍须加 FLAG_SECURE", background.flags and secureFlag != 0)
        assertTrue(background.flags and blurFlag == 0)
        assertEquals(0, background.blurRadius)
    }
}
