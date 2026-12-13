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

    /**
     * 执行一次调用；失败以 [AiResult.Failed] 返回，不抛异常。
     *
     * [toolsJson] 是给模型看的工具清单（OpenAI 兼容的 tools 字段）；
     * 为 null 表示本次不提供工具。**只有只读工具会被放进这个清单**。
     */
    suspend fun generate(
        request: AiRequest,
        toolsJson: String? = null,
    ): AiResult

    /**
     * 流式调用：逐块把增量文本回调给界面。
     *
     * 默认实现报「不支持流式」而不是退化成一次性返回 ——
     * 一次性返回会让界面在模型生成期间一直空着，用户以为卡死。
     */
    suspend fun generateStreaming(
        request: AiRequest,
        onDelta: (String) -> Unit,
        toolsJson: String? = null,
    ): AiResult = AiResult.Unavailable("该提供方不支持流式输出")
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

        /** 注册一个提供方；同 id 的先移除再添加，避免注册两次就调用两次 */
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
        suspend fun firstAvailable(): AiProvider? = select().provider

        /**
         * 挑一个可用提供方，并同时给出它的能力快照。
         *
         * 为什么把「挑提供方」和「报不可用的原因」放在一起：
         * 「还没配服务地址」和「设备密钥库坏了」对用户是两件完全不同的事，
         * 只返回 null 的话界面只能说「AI 不可用」，用户无从下手。
         */
        suspend fun select(): Selection {
            // 真实 App 启动时 provider 注册已挪到后台；注册表为空才需要等。
            // 测试通常自己注册好 provider，因此会立即返回。
            if (providers().isEmpty()) AiStartupGate.awaitReady()
            val list = providers()
            if (list.isEmpty()) {
                return Selection(
                    provider = null,
                    capabilities = AiCapabilities(reason = "未注册任何 AI 提供方"),
                )
            }
            var firstReason: String? = null
            for (provider in list) {
                val caps = runCatching { provider.capabilities() }.getOrNull() ?: continue
                if (caps.isAvailable) return Selection(provider = provider, capabilities = caps)
                if (firstReason == null) firstReason = caps.reason
            }
            return Selection(
                provider = null,
                capabilities = AiCapabilities(reason = firstReason ?: "AI 提供方均不可用"),
            )
        }

        /** 挑选结果：拿到提供方的同时拿到它的能力快照 */
        data class Selection(
            val provider: AiProvider?,
            val capabilities: AiCapabilities,
        )
    }
