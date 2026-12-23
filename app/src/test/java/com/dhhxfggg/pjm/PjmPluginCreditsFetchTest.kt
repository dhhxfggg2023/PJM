package com.dhhxfggg.pjm

import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.plugin.PjmPlugin
import com.dhhxfggg.pjm.domain.plugin.PjmPluginHost
import com.dhhxfggg.pjm.domain.plugin.PjmPluginManifest
import com.dhhxfggg.pjm.domain.plugin.PjmPluginProvider
import com.dhhxfggg.pjm.domain.plugin.PjmPluginSecureStore
import com.dhhxfggg.pjm.domain.plugin.PluginHttpBridge
import com.dhhxfggg.pjm.domain.util.UiText
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 插件积分查询的宿主侧转发守卫：解析插件返回的 JSON，坏数据不抛异常、不编造余额。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PjmPluginCreditsFetchTest {
    private class FakePlugin(
        private val reply: String,
    ) : PjmPlugin {
        var lastMethod: String? = null

        override fun call(
            method: String,
            argsJson: String,
        ): String {
            lastMethod = method
            return reply
        }
    }

    private fun provider(reply: String): Pair<PjmPluginProvider, FakePlugin> {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val fake = FakePlugin(reply)
        val manifest =
            PjmPluginManifest(
                id = "plugin.credits",
                name = "Credits",
                description = "test",
                version = "1",
                entryClass = "pjm.plugin.Entry",
                dexFiles = listOf("classes.dex"),
                allowHosts = listOf("127.0.0.1"),
                capabilities = listOf(PjmPluginManifest.CAPABILITY_AI_PROVIDER),
            )
        val host = PjmPluginHost(manifest, PluginHttpBridge(), PjmPluginSecureStore(context))
        return PjmPluginProvider("plugin.credits", "Credits", fake, host) { null } to fake
    }

    @Test
    fun returnsPointsFromOkReply() =
        runBlocking {
            val (p, fake) = provider("""{"ok":true,"points":1001}""")
            assertEquals(1001L to null, p.fetchCredits())
            assertEquals("credits.fetch", fake.lastMethod)
        }

    @Test
    fun surfacesPluginErrorWithoutPoints() =
        runBlocking {
            val (p, _) = provider("""{"ok":false,"error":"not logged in"}""")
            assertEquals(null to UiText.DynamicString("not logged in"), p.fetchCredits())
        }

    @Test
    fun rejectsMalformedOrMissingPoints() =
        runBlocking {
            val (badJson, _) = provider("not json")
            assertEquals(null to UiText.StringResource(R.string.plugin_ui_credits_unsupported), badJson.fetchCredits())
            val (missing, _) = provider("""{"ok":true}""")
            assertEquals(null to UiText.StringResource(R.string.plugin_ui_credits_invalid_format), missing.fetchCredits())
            val (notNumber, _) = provider("""{"ok":true,"points":"many"}""")
            assertEquals(null to UiText.StringResource(R.string.plugin_ui_credits_invalid_format), notNumber.fetchCredits())
            val (zero, _) = provider("""{"ok":true,"points":0}""")
            assertEquals(0L to null, zero.fetchCredits())
        }
}
