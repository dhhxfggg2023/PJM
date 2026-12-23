package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.AiAvailability
import com.dhhxfggg.pjm.domain.ai.AiCapabilities
import com.dhhxfggg.pjm.domain.ai.AiEngine
import com.dhhxfggg.pjm.domain.ai.AiProvider
import com.dhhxfggg.pjm.domain.ai.AiProviderRegistry
import com.dhhxfggg.pjm.domain.ai.AiRequest
import com.dhhxfggg.pjm.domain.ai.AiResult
import com.dhhxfggg.pjm.domain.ai.AiTask
import com.dhhxfggg.pjm.domain.ai.RegistryAiEngine
import com.dhhxfggg.pjm.domain.util.UiText
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * AI 接口的契约测试。
 *
 * 这些用例锁住的是**边界行为**，不是具体模型输出：
 * 没有提供方时必须报「不可用」而不是失败；提供方抛异常时必须转成失败而不是抛出去。
 */
class AiEngineTest {
    private class FakeProvider(
        override val id: String,
        private val available: Boolean,
        private val result: AiResult = AiResult.Success("ok", id),
        private val throwOnGenerate: Boolean = false,
    ) : AiProvider {
        override suspend fun capabilities(): AiCapabilities =
            AiCapabilities(
                availability = if (available) AiAvailability.ON_DEVICE else AiAvailability.UNAVAILABLE,
                providerId = id,
                reason = if (available) null else UiText.DynamicString("不可用"),
            )

        override suspend fun generate(
            request: AiRequest,
            toolsJson: String?,
        ): AiResult {
            if (throwOnGenerate) throw IllegalStateException("boom")
            return result
        }
    }

    @Test
    fun noProviderMeansUnavailableNotFailure() {
        val engine = RegistryAiEngine(AiProviderRegistry())
        val caps = runBlocking { engine.capabilities() }
        assertFalse(caps.isAvailable)
        assertEquals(AiAvailability.UNAVAILABLE, caps.availability)
        val result = runBlocking { engine.generate(AiRequest(AiTask.QA, "hi")) }
        assertTrue(result is AiResult.Unavailable)
    }

    @Test
    fun registeredAvailableProviderIsUsed() {
        val registry = AiProviderRegistry()
        registry.register(FakeProvider("test", available = true, result = AiResult.Success("答案", "test")))
        val engine = RegistryAiEngine(registry)
        val caps = runBlocking { engine.capabilities() }
        assertTrue(caps.isAvailable)
        assertEquals("test", caps.providerId)
        val result = runBlocking { engine.generate(AiRequest(AiTask.QA, "hi")) }
        assertEquals("答案", (result as AiResult.Success).text)
    }

    @Test
    fun unavailableProviderIsSkipped() {
        val registry = AiProviderRegistry()
        registry.register(FakeProvider("dead", available = false))
        registry.register(FakeProvider("live", available = true, result = AiResult.Success("好", "live")))
        val engine = RegistryAiEngine(registry)
        val result = runBlocking { engine.generate(AiRequest(AiTask.QA, "hi")) }
        assertEquals("好", (result as AiResult.Success).text)
    }

    @Test
    fun providerExceptionBecomesFailedResult() {
        val registry = AiProviderRegistry()
        registry.register(FakeProvider("boom", available = true, throwOnGenerate = true))
        val engine = RegistryAiEngine(registry)
        val result = runBlocking { engine.generate(AiRequest(AiTask.QA, "hi")) }
        assertTrue(result is AiResult.Failed)
        // 提供方抛出的异常信息属于外部原文，原样透传（解析后仍是 "boom"）
        assertEquals(UiText.DynamicString("boom"), (result as AiResult.Failed).message)
    }

    @Test
    fun sameProviderIdReplacesPrevious() {
        val registry = AiProviderRegistry()
        registry.register(FakeProvider("dup", available = true, result = AiResult.Success("old", "dup")))
        registry.register(FakeProvider("dup", available = true, result = AiResult.Success("new", "dup")))
        val engine = RegistryAiEngine(registry)
        val result = runBlocking { engine.generate(AiRequest(AiTask.QA, "hi")) }
        assertEquals("new", (result as AiResult.Success).text)
        assertEquals(1, registry.providers().size)
    }

    @Test
    fun unregisterRemovesProvider() {
        val registry = AiProviderRegistry()
        val provider = FakeProvider("x", available = true)
        registry.register(provider)
        registry.unregister(provider)
        val engine = RegistryAiEngine(registry)
        assertFalse(runBlocking { engine.capabilities() }.isAvailable)
    }

    @Test
    fun engineIsUsableAsInterface() {
        val engine: AiEngine = RegistryAiEngine(AiProviderRegistry())
        assertFalse(runBlocking { engine.capabilities() }.isAvailable)
    }
}
