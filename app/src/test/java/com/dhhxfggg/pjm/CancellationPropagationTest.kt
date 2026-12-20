package com.dhhxfggg.pjm

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.ai.AiAvailability
import com.dhhxfggg.pjm.domain.ai.AiCapabilities
import com.dhhxfggg.pjm.domain.ai.AiProvider
import com.dhhxfggg.pjm.domain.ai.AiProviderRegistry
import com.dhhxfggg.pjm.domain.ai.AiRequest
import com.dhhxfggg.pjm.domain.ai.AiResult
import com.dhhxfggg.pjm.domain.ai.RegistryAiEngine
import com.dhhxfggg.pjm.domain.plugin.PjmPlugin
import com.dhhxfggg.pjm.domain.plugin.PjmPluginHost
import com.dhhxfggg.pjm.domain.plugin.PjmPluginManifest
import com.dhhxfggg.pjm.domain.plugin.PjmPluginProvider
import com.dhhxfggg.pjm.domain.plugin.PjmPluginSecureStore
import com.dhhxfggg.pjm.domain.plugin.PluginHttpBridge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 取消必须原样传播，不能被包成 AiResult.Failed。
 *
 * 回归点：RegistryAiEngine 与 PjmPluginProvider 曾用 runCatching / catch(Exception) 吞掉
 * CancellationException，上层（ChatService.send）看不到取消，已落库的提问与工具回执不会回滚。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CancellationPropagationTest {
    private class CancellingProvider : AiProvider {
        override val id: String = "cancelling"

        override suspend fun capabilities(): AiCapabilities = AiCapabilities(availability = AiAvailability.REMOTE, providerId = id)

        override suspend fun generate(
            request: AiRequest,
            toolsJson: String?,
        ): AiResult = throw CancellationException("user pressed stop")
    }

    @Test
    fun registryEngineRethrowsCancellation() =
        runBlocking {
            val registry = AiProviderRegistry()
            registry.register(CancellingProvider())
            val engine = RegistryAiEngine(registry)
            try {
                engine.generate(AiRequest(task = com.dhhxfggg.pjm.domain.ai.AiTask.QA, prompt = "p"))
                fail("取消必须原样抛出，而不是返回 Failed")
            } catch (e: CancellationException) {
                assertTrue("应保留原始取消", e.message?.contains("stop") == true)
            }
        }

    private class CancellingPlugin : PjmPlugin {
        override fun call(
            method: String,
            argsJson: String,
        ): String = throw CancellationException("cancelled inside plugin")
    }

    @Test
    fun pluginProviderRethrowsCancellation() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Application>()
            val manifest =
                PjmPluginManifest(
                    id = "plugin.cancel",
                    name = "Cancel",
                    description = "test",
                    version = "1",
                    entryClass = "pjm.plugin.Entry",
                    dexFiles = listOf("classes.dex"),
                    allowHosts = emptyList(),
                    capabilities = listOf(PjmPluginManifest.CAPABILITY_AI_PROVIDER),
                )
            val host = PjmPluginHost(manifest, PluginHttpBridge(), PjmPluginSecureStore(context))
            val profile =
                com.dhhxfggg.pjm.domain.ai.AiProviderProfile(
                    id = "profile-1",
                    name = "Cancel",
                    presetId = "plugin:plugin.cancel",
                    baseUrl = "",
                    currentModelId = "m",
                    models =
                        listOf(
                            com.dhhxfggg.pjm.domain.ai
                                .AiModelEntry(id = "m"),
                        ),
                )
            val provider = PjmPluginProvider("plugin.cancel", "Cancel", CancellingPlugin(), host) { profile }
            try {
                provider.generateStreaming(AiRequest(task = com.dhhxfggg.pjm.domain.ai.AiTask.QA, prompt = "p"), onDelta = {})
                fail("插件里的取消必须原样抛出")
            } catch (e: CancellationException) {
                assertTrue("应保留原始取消", e.message?.contains("cancelled inside plugin") == true)
            }
        }
}
