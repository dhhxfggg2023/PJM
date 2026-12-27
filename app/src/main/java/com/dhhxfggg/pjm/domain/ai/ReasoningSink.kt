package com.dhhxfggg.pjm.domain.ai

import com.dhhxfggg.pjm.domain.plugin.PjmPluginProvider

/**
 * 思考增量接收器：由当前聊天轮次临时挂上，不改 [AiProvider.generateStreaming] 接口，
 * 避免波及所有测试假 provider。两类流式提供方各持有一个同口径的可变槽位。
 */
internal class ReasoningSink(
    private val onDelta: (String) -> Unit,
) {
    private var targets: List<AiProvider> = emptyList()

    fun attach(provider: AiProvider): ReasoningSink {
        targets =
            buildList {
                if (provider is RemoteAiProvider) add(provider)
                if (provider is PjmPluginProvider) add(provider)
            }
        targets.forEach { setSink(it, onDelta) }
        return this
    }

    fun clear() {
        targets.forEach { setSink(it, null) }
    }

    private fun setSink(
        provider: AiProvider,
        sink: ((String) -> Unit)?,
    ) {
        when (provider) {
            is RemoteAiProvider -> provider.reasoningSink = sink
            is PjmPluginProvider -> provider.reasoningSink = sink
            else -> Unit
        }
    }
}
