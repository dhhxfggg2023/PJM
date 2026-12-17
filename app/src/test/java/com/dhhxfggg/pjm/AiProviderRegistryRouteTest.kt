package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.AiAvailability
import com.dhhxfggg.pjm.domain.ai.AiCapabilities
import com.dhhxfggg.pjm.domain.ai.AiProvider
import com.dhhxfggg.pjm.domain.ai.AiProviderProfile
import com.dhhxfggg.pjm.domain.ai.AiProviderRegistry
import com.dhhxfggg.pjm.domain.ai.AiRequest
import com.dhhxfggg.pjm.domain.ai.AiResult
import com.dhhxfggg.pjm.domain.ai.RemoteAiProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 注册表按活动档案路由的守卫。
 *
 * 同时注册内置远端提供方和多个插件提供方时，「第一个可用即选中」会让注册顺序
 * 决定请求被谁接走。这里钉死：绑定 route 后只看档案指向的目标，不绑定时保持旧行为。
 */
class AiProviderRegistryRouteTest {
    private class StubProvider(
        override val id: String,
    ) : AiProvider {
        override suspend fun capabilities(): AiCapabilities = AiCapabilities(availability = AiAvailability.REMOTE, providerId = id)

        override suspend fun generate(
            request: AiRequest,
            toolsJson: String?,
        ): AiResult = AiResult.Success(text = id, providerId = id)
    }

    private fun profile(presetId: String) =
        AiProviderProfile(
            id = "profile-1",
            name = "p",
            presetId = presetId,
            baseUrl = "",
            currentModelId = "m",
        )

    @Test
    fun boundRouteSelectsPluginProvider() =
        runBlocking {
            val registry = AiProviderRegistry()
            registry.register(StubProvider(RemoteAiProvider.ID))
            registry.register(StubProvider(AiProviderRegistry.PLUGIN_PROVIDER_PREFIX + "demo"))
            registry.bindProfileRoute { profile("plugin:demo") }
            assertEquals(
                AiProviderRegistry.PLUGIN_PROVIDER_PREFIX + "demo",
                registry.select().provider?.id,
            )
        }

    @Test
    fun boundRouteSelectsRemoteForNormalProfile() =
        runBlocking {
            val registry = AiProviderRegistry()
            registry.register(StubProvider(AiProviderRegistry.PLUGIN_PROVIDER_PREFIX + "demo"))
            registry.register(StubProvider(RemoteAiProvider.ID))
            registry.bindProfileRoute { profile("custom") }
            assertEquals(RemoteAiProvider.ID, registry.select().provider?.id)
        }

    @Test
    fun missingBoundTargetDoesNotFallBack() =
        runBlocking {
            val registry = AiProviderRegistry()
            registry.register(StubProvider(RemoteAiProvider.ID))
            registry.bindProfileRoute { profile("plugin:missing") }
            assertNull(registry.select().provider)
        }

    @Test
    fun noRouteKeepsLegacyFirstAvailable() =
        runBlocking {
            val registry = AiProviderRegistry()
            registry.register(StubProvider("first"))
            registry.register(StubProvider("second"))
            assertEquals("first", registry.select().provider?.id)
        }
}
