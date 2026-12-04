package com.dhhxfggg.pjm.domain.ai

import javax.inject.Inject
import javax.inject.Singleton

/**
 * 一个具体的 AI 提供方（端侧模型、远端服务、本地规则引擎……）。
 *
 * 与 [AiEngine] 的区别：引擎是应用唯一入口，负责「挑一个可用提供方」；
 * 提供方是具体实现，各自只关心自己的调用细节。
 */
interface AiProvider {
    /** 提供方标识，用于日志与能力快照 */
    val id: String

    /** 本提供方的能力（是否可用、为什么不可用） */
    suspend fun capabilities(): AiCapabilities

    /** 执行一次调用；失败以 [AiResult.Failed] 返回，不抛异常 */
    suspend fun generate(request: AiRequest): AiResult
}

/**
 * 提供方注册表。
 *
 * 提供方是**运行期注册**的：厂商 SDK 的可用性取决于设备（有没有 Play 服务、
 * 有没有装模型、什么系统版本），这些在编译期无法确定。
 *
 * 同 id 的提供方重复注册时后者覆盖前者，避免注册两次导致调用两次。
 */
@Singleton
class AiProviderRegistry
    @Inject
    constructor() {
        private val providers = java.util.concurrent.CopyOnWriteArrayList<AiProvider>()

        /** 注册一个提供方；同 id 的旧实现会被替换 */
        fun register(provider: AiProvider) {
            providers.removeAll { it.id == provider.id }
            providers.add(provider)
        }

        /** 注销一个提供方 */
        fun unregister(provider: AiProvider) {
            providers.remove(provider)
        }

        /** 当前已注册的提供方快照 */
        fun providers(): List<AiProvider> = providers.toList()

        /** 取出第一个报告「可用」的提供方；没有则返回 null */
        suspend fun firstAvailable(): AiProvider? {
            for (provider in providers()) {
                val caps = runCatching { provider.capabilities() }.getOrNull() ?: continue
                if (caps.isAvailable) return provider
            }
            return null
        }
    }
