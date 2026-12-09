package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.ui.screen.chat.isOpenableHttpUrl
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * AI 回复里的链接只能放行安全协议。
 *
 * 这些链接是不可信内容：javascript:/file:/data: 一旦被 ACTION_VIEW 打开，
 * 轻则乱跳、重则触发恶意意图。只认带主机名的 http/https。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChatLinkSafetyTest {
    @Test
    fun httpAndHttpsWithHost_areAllowed() {
        assertTrue(isOpenableHttpUrl("https://example.com/path?q=1"))
        assertTrue(isOpenableHttpUrl("http://example.com"))
        assertTrue(isOpenableHttpUrl("HTTPS://EXAMPLE.COM/A"))
    }

    @Test
    fun dangerousSchemes_areRejected() {
        assertFalse(isOpenableHttpUrl("javascript:alert(1)"))
        assertFalse(isOpenableHttpUrl("file:///data/data/com.x"))
        assertFalse(isOpenableHttpUrl("data:text/html,<script>x</script>"))
        assertFalse(isOpenableHttpUrl("tel:12345"))
    }

    @Test
    fun malformedOrHostless_areRejected() {
        assertFalse(isOpenableHttpUrl("not a url"))
        assertFalse(isOpenableHttpUrl("https:///no-host"))
        assertFalse(isOpenableHttpUrl(""))
    }
}
