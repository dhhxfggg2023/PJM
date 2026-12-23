package com.dhhxfggg.pjm.domain.ai

import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.util.UiText
import java.util.concurrent.atomic.AtomicReference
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
    ): AiResult = AiResult.Unavailable(AiFailureMessages.streamUnsupported())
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

        /**
         * 当前活动档案的来源；null = 未绑定（单测/纯注册表用法，保持「第一个可用即选中」）。
         *
         * 真实 App 由插件管理器在启动时绑定到 [AiProviderStore.loadActive]。
         */
        private val profileRoute = AtomicReference<(suspend () -> AiProviderProfile?)?>(null)

        /**
         * 绑定「当前活动档案」来源，使 [select] 按档案路由而不是「第一个可用即选中」。
         *
         * 同时注册内置远端提供方与多个插件提供方时，只有按活动档案的 presetId 选，
         * 才不会因为注册顺序让别的提供方抢走请求。
         */
        fun bindProfileRoute(source: suspend () -> AiProviderProfile?) {
            profileRoute.set(source)
        }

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
                    capabilities = AiCapabilities(reason = AiFailureMessages.str(R.string.ai_err_no_provider_registered)),
                )
            }
            val route = profileRoute.get()
            if (route != null) {
                val active =
                    try {
                        route.invoke()
                    } catch (e: Throwable) {
                        null
                    }
                if (active == null) {
                    // 没有生效档案：只报原因，不擅自选一个插件或远端顶上。
                    var reason: UiText? = null
                    for (provider in list) {
                        val caps =
                            try {
                                provider.capabilities()
                            } catch (e: Throwable) {
                                null
                            }
                        if (caps != null && !caps.isAvailable) {
                            reason = caps.reason
                            break
                        }
                    }
                    return Selection(
                        provider = null,
                        capabilities = AiCapabilities(reason = reason ?: AiFailureMessages.str(R.string.ai_err_not_configured)),
                    )
                }
                val targetId =
                    if (active.isPluginProfile) {
                        PLUGIN_PROVIDER_PREFIX + active.pluginId
                    } else {
                        RemoteAiProvider.ID
                    }
                val target =
                    list.firstOrNull { it.id == targetId }
                        ?: return Selection(
                            provider = null,
                            capabilities =
                                AiCapabilities(
                                    reason =
                                        if (active.isPluginProfile) {
                                            AiFailureMessages.str(R.string.ai_err_plugin_unloaded)
                                        } else {
                                            AiFailureMessages.str(R.string.ai_err_provider_not_ready)
                                        },
                                ),
                        )
                val caps =
                    try {
                        target.capabilities()
                    } catch (e: Throwable) {
                        return Selection(provider = null, capabilities = AiCapabilities(reason = AiFailureMessages.str(R.string.ai_err_provider_status_failed)))
                    }
                return Selection(provider = if (caps.isAvailable) target else null, capabilities = caps)
            }
            var firstReason: UiText? = null
            for (provider in list) {
                val caps = runCatching { provider.capabilities() }.getOrNull() ?: continue
                if (caps.isAvailable) return Selection(provider = provider, capabilities = caps)
                if (firstReason == null) firstReason = caps.reason
            }
            return Selection(
                provider = null,
                capabilities = AiCapabilities(reason = firstReason ?: AiFailureMessages.str(R.string.ai_err_all_providers_unavailable)),
            )
        }

        /** 挑选结果：拿到提供方的同时拿到它的能力快照 */
        data class Selection(
            val provider: AiProvider?,
            val capabilities: AiCapabilities,
        )

        companion object {
            /** 插件提供方在注册表里的 id 前缀；后接插件 id */
            const val PLUGIN_PROVIDER_PREFIX = "plugin:"
        }
    }
