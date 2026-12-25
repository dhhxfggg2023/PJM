package com.dhhxfggg.pjm

import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 发现页音频渲染器底部留白回归测试。
 *
 * 真机点击验收发现：音频模式的播放/暂停按钮被底部导航栏压住半截 ——
 * DiscoveryItemRenderer 把 bottomPadding 传给了视频渲染器，却漏传给音频渲染器。
 * 这条守卫锁定音频渲染器必须接收并应用 bottomPadding。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DiscoveryAudioBottomPaddingTest {
    @Test
    fun audioRendererReceivesAndAppliesBottomPadding() {
        val src = File("src/main/java/com/dhhxfggg/pjm/ui/screen/discovery/DiscoveryRenderers.kt").readText()
        val call = src.substringAfter("is DiscoveryItem.Audio ->").substringBefore("is DiscoveryItem.Video ->")
        assertTrue("音频渲染器调用点必须传入 bottomPadding", call.contains("bottomPadding = bottomPadding"))
        val def = src.substringAfter("internal fun DiscoveryAudioRenderer(").substringBefore(") {")
        assertTrue("音频渲染器签名必须声明 bottomPadding", def.contains("bottomPadding: Dp"))
        val body = src.substringAfter("internal fun DiscoveryAudioRenderer(")
        assertTrue("音频渲染器根容器必须应用 padding(bottom = bottomPadding)", body.contains(".padding(bottom = bottomPadding)"))
    }
}
