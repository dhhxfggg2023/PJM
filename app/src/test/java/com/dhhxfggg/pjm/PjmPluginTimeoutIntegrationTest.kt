package com.dhhxfggg.pjm

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.ai.AiProviderProfile
import com.dhhxfggg.pjm.domain.ai.AiRequest
import com.dhhxfggg.pjm.domain.ai.AiResult
import com.dhhxfggg.pjm.domain.ai.AiTask
import com.dhhxfggg.pjm.domain.plugin.PjmPlugin
import com.dhhxfggg.pjm.domain.plugin.PjmPluginHost
import com.dhhxfggg.pjm.domain.plugin.PjmPluginManifest
import com.dhhxfggg.pjm.domain.plugin.PjmPluginProtocol
import com.dhhxfggg.pjm.domain.plugin.PjmPluginProvider
import com.dhhxfggg.pjm.domain.plugin.PjmPluginSecureStore
import com.dhhxfggg.pjm.domain.plugin.PluginHttpBridge
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/** PjmPluginProvider 与超时执行器集成：超时原因全部类型化 UiText，英文不含中文 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PjmPluginTimeoutIntegrationTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    private fun ctx(locale: Locale): Context {
        val cfg = Configuration(app.resources.configuration).apply { setLocale(locale) }
        return app.createConfigurationContext(cfg)
    }

    private val manifest =
        PjmPluginManifest(
            id = "plugin.hang",
            name = "Hang",
            description = "hang test",
            version = "1",
            entryClass = "pjm.plugin.Entry",
            dexFiles = listOf("classes.dex"),
            allowHosts = listOf("api.example.com"),
            capabilities = listOf(PjmPluginManifest.CAPABILITY_AI_PROVIDER),
        )

    private fun profile() =
        AiProviderProfile(
            id = "p1",
            name = "P",
            presetId = "plugin:plugin.hang",
            baseUrl = "",
            currentModelId = "m1",
        )

    @Test
    fun hangingModelsFetchReturnsTypedLocalizedTimeout() =
        runBlocking {
            val stop = AtomicBoolean(false)
            val plugin =
                object : PjmPlugin {
                    override fun call(
                        method: String,
                        argsJson: String,
                    ): String {
                        while (!stop.get()) Thread.sleep(30)
                        return """{"ok":true,"models":[]}"""
                    }
                }
            val host = PjmPluginHost(manifest, PluginHttpBridge(), PjmPluginSecureStore(app))
            val provider =
                PjmPluginProvider(
                    pluginId = "plugin.hang",
                    displayName = "Hang",
                    instance = plugin,
                    host = host,
                    profileLookup = { profile() },
                    callTimeoutOverrides = mapOf(PjmPluginProtocol.PLUGIN_MODELS_FETCH to 100L),
                )
            try {
                val (models, error) = provider.fetchModels()
                assertTrue(models == null)
                assertNotNull(error)
                val en = error!!.asString(ctx(Locale.ENGLISH))
                val zh = error.asString(ctx(Locale.SIMPLIFIED_CHINESE))
                assertFalse("英文超时提示不应出现中文：$en", en.any { it in '\u4e00'..'\u9fff' })
                assertTrue("中文提示应说明超时：$zh", zh.contains("超时"))
            } finally {
                stop.set(true)
                provider.closeQuietly()
            }
        }

    @Test
    fun hangingChatStreamReturnsAiResultFailedWithLocalizedText() =
        runBlocking {
            val stop = AtomicBoolean(false)
            val plugin =
                object : PjmPlugin {
                    override fun call(
                        method: String,
                        argsJson: String,
                    ): String {
                        if (method == PjmPluginProtocol.PLUGIN_AUTH_STATUS) return """{"ok":true,"loggedIn":true}"""
                        while (!stop.get()) Thread.sleep(30)
                        return """{"ok":true,"text":"hi"}"""
                    }
                }
            val host = PjmPluginHost(manifest, PluginHttpBridge(), PjmPluginSecureStore(app))
            val provider =
                PjmPluginProvider(
                    pluginId = "plugin.hang",
                    displayName = "Hang",
                    instance = plugin,
                    host = host,
                    profileLookup = { profile() },
                    callTimeoutOverrides = mapOf(PjmPluginProtocol.PLUGIN_CHAT to 120L),
                )
            try {
                assertTrue(provider.capabilities().isAvailable)
                val result = provider.generate(AiRequest(AiTask.QA, "hi"))
                assertTrue(result is AiResult.Failed)
                val msg = (result as AiResult.Failed).message.asString(ctx(Locale.ENGLISH))
                assertFalse("英文失败原因不应出现中文：$msg", msg.any { it in '\u4e00'..'\u9fff' })
            } finally {
                stop.set(true)
                provider.closeQuietly()
            }
        }
}
