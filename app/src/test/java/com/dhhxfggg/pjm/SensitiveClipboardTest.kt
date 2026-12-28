package com.dhhxfggg.pjm

import android.app.Application
import android.content.ClipDescription
import com.dhhxfggg.pjm.ui.component.buildSensitiveClipData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SensitiveClipboardTest {
    @Test
    fun sensitiveClipMarksExtraIsSensitiveOnTiramisuAndAbove() {
        val clip = buildSensitiveClipData("pjm_ai", "柜内摘要：私聊内容")
        assertEquals("柜内摘要：私聊内容", clip.getItemAt(0).text.toString())
        assertTrue(
            "API 33+ 剪贴板描述必须写入 EXTRA_IS_SENSITIVE=true",
            clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true,
        )
    }

    @Test
    @Config(sdk = [32], application = Application::class)
    fun sensitiveClipOnAndroid12KeepsTextWithoutCrashing() {
        val clip = buildSensitiveClipData("pjm_ai", "普通文本")
        assertEquals("普通文本", clip.getItemAt(0).text.toString())
    }
}
