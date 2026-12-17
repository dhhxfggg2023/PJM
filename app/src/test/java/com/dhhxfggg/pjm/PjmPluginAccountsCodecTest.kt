package com.dhhxfggg.pjm

import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.plugin.PjmPlugin
import com.dhhxfggg.pjm.domain.plugin.PjmPluginHost
import com.dhhxfggg.pjm.domain.plugin.PjmPluginManifest
import com.dhhxfggg.pjm.domain.plugin.PjmPluginProtocol
import com.dhhxfggg.pjm.domain.plugin.PjmPluginProvider
import com.dhhxfggg.pjm.domain.plugin.PjmPluginSecureStore
import com.dhhxfggg.pjm.domain.plugin.PjmPluginWireCodec
import com.dhhxfggg.pjm.domain.plugin.PluginHttpBridge
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 插件账号池的 JSON 解码与 provider 转发守卫。
 * 坏输入一律返回 null/false，不把异常抛进设置页。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PjmPluginAccountsCodecTest {
    @Test
    fun decodeAccountsValid() {
        val raw =
            """{"ok":true,"accounts":[{"id":"a1","label":"user@a","active":true},{"id":"a2","label":"user@b","active":false}],"activeId":"a1"}"""
        val (accounts, activeId) = PjmPluginWireCodec.decodeAccounts(raw)
        assertEquals("a1", activeId)
        assertEquals(2, accounts?.size)
        assertEquals(PjmPluginWireCodec.PluginAccount("a1", "user@a", true), accounts?.first())
    }

    @Test
    fun decodeAccountsEmptyAndFallbackLabel() {
        val (accounts, activeId) = PjmPluginWireCodec.decodeAccounts("""{"ok":true,"accounts":[]}""")
        assertTrue(accounts?.isEmpty() == true)
        assertNull(activeId)
        val (one, _) = PjmPluginWireCodec.decodeAccounts("""{"ok":true,"accounts":[{"id":"x"}]}""")
        assertEquals("x", one?.first()?.label)
        assertFalse(one?.first()?.active ?: true)
    }

    @Test
    fun decodeAccountsMalformedAndFailure() {
        assertTrue(PjmPluginWireCodec.decodeAccounts("not json").first == null)
        assertTrue(PjmPluginWireCodec.decodeAccounts("[]").first == null)
        val (accounts, activeId) = PjmPluginWireCodec.decodeAccounts("""{"ok":false,"error":"401"}""")
        assertNull(accounts)
        assertNull(activeId)
    }

    /** 假插件：按方法名返回协议 JSON，并记录最近一次参数 */
    private class FakePlugin : PjmPlugin {
        var lastArgs = mutableMapOf<String, String>()

        override fun call(
            method: String,
            argsJson: String,
        ): String {
            lastArgs[method] = argsJson
            return when (method) {
                "auth.accounts" -> """{"ok":true,"accounts":[{"id":"a","label":"A","active":true}],"activeId":"a"}"""
                "auth.select", "auth.remove" -> """{"ok":true}"""
                else -> """{"ok":false,"error":"unknown"}"""
            }
        }
    }

    @Test
    fun providerForwardsAccountCalls() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<android.content.Context>()
            val fake = FakePlugin()
            val manifest =
                PjmPluginManifest(
                    id = "plugin.test",
                    name = "Test",
                    description = "test",
                    version = "1",
                    entryClass = "pjm.plugin.Entry",
                    dexFiles = listOf("classes.dex"),
                    allowHosts = listOf("127.0.0.1"),
                    capabilities = listOf(PjmPluginManifest.CAPABILITY_AI_PROVIDER),
                )
            val host = PjmPluginHost(manifest, PluginHttpBridge(), PjmPluginSecureStore(context))
            val provider = PjmPluginProvider("plugin.test", "Test", fake, host) { null }

            val (accounts, activeId) = provider.accounts()
            assertEquals("a", activeId)
            assertEquals(1, accounts?.size)
            val (okSelect, _) = provider.selectAccount("b")
            assertTrue(okSelect)
            assertEquals("""{"id":"b"}""", fake.lastArgs[PjmPluginProtocol.PLUGIN_AUTH_SELECT])
            val (okRemove, _) = provider.removeAccount("a")
            assertTrue(okRemove)
            assertEquals("""{"id":"a"}""", fake.lastArgs[PjmPluginProtocol.PLUGIN_AUTH_REMOVE])
        }
}
