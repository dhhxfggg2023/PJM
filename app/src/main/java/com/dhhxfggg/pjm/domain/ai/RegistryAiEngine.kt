package com.dhhxfggg.pjm.domain.ai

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
                    ?: return AiResult.Unavailable(selection.capabilities.reason ?: "AI 不可用")
            return runCatching { provider.generate(request) }
                .getOrElse { error ->
                    AiResult.Failed(
                        message = error.message ?: error.javaClass.simpleName,
                        cause = error,
                    )
                }
        }
    }
