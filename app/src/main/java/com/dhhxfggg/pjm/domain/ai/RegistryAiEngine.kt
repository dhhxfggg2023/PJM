package com.dhhxfggg.pjm.domain.ai

import com.dhhxfggg.pjm.R
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 默认 [AiEngine] 实现：从注册表里挑一个可用提供方。
 *
 * 可用性判定只有**一个所有者**：[AiProviderRegistry.select]。
 * 引擎不再自己遍历一遍 —— 两处各判一次「谁可用」，
 * 迟早会出现「引擎说可用、实际调起来失败」的裂缝。
 */
@Singleton
class RegistryAiEngine
    @Inject
    constructor(
        private val registry: AiProviderRegistry,
    ) : AiEngine {
        override suspend fun capabilities(): AiCapabilities = registry.select().capabilities

        override suspend fun generate(request: AiRequest): AiResult {
            val selection = registry.select()
            val provider =
                selection.provider
                    ?: return AiResult.Unavailable(selection.capabilities.reason ?: AiFailureMessages.str(R.string.ai_err_ai_unavailable))
            // 取消不是失败：runCatching 会把 CancellationException 一起接住并转成 Failed，
            // 调用方（如 ChatService.send）就看不到取消，已落库的提问与工具回执不会回滚。
            return try {
                provider.generate(request)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (error: Throwable) {
                AiResult.Failed(
                    message = AiFailureMessages.raw(error.message ?: error.javaClass.simpleName),
                    cause = error,
                )
            }
        }
    }
