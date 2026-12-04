package com.dhhxfggg.pjm.domain.ai

import javax.inject.Inject
import javax.inject.Singleton

/**
 * 默认 [AiEngine] 实现：从注册表里挑一个可用提供方。
 *
 * 没有提供方时（当前状态）一切调用都返回 [AiResult.Unavailable]，
 * 调用方据此隐藏 AI 入口即可 —— 应用在完全没有 AI 的情况下行为与现在完全一致。
 */
@Singleton
class RegistryAiEngine
    @Inject
    constructor(
        private val registry: AiProviderRegistry,
    ) : AiEngine {
        override suspend fun capabilities(): AiCapabilities {
            val providers = registry.providers()
            if (providers.isEmpty()) {
                return AiCapabilities(reason = "未注册任何 AI 提供方")
            }
            for (provider in providers) {
                val caps = runCatching { provider.capabilities() }.getOrNull() ?: continue
                if (caps.isAvailable) return caps
            }
            // 有提供方但都不可用：把第一个给出的原因带出去，便于定位。
            val firstReason =
                providers.firstNotNullOfOrNull {
                    runCatching { it.capabilities() }.getOrNull()?.reason
                }
            return AiCapabilities(reason = firstReason ?: "AI 提供方均不可用")
        }

        override suspend fun generate(request: AiRequest): AiResult {
            val provider = registry.firstAvailable()
            return provider?.let {
                runCatching { it.generate(request) }
                    .getOrElse { error ->
                        AiResult.Failed(
                            message = error.message ?: error.javaClass.simpleName,
                            cause = error,
                        )
                    }
            } ?: AiResult.Unavailable(
                capabilities().reason ?: "AI 不可用",
            )
        }
    }
