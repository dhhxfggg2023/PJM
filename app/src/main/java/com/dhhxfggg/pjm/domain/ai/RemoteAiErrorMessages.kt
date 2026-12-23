package com.dhhxfggg.pjm.domain.ai

import com.dhhxfggg.pjm.domain.util.UiText

/**
 * 远程提供方的错误文案映射（薄委托）。
 *
 * 真正的映射表在 [AiFailureMessages]：那是一个不依赖 HTTP client 或配置的纯工厂，
 * 产出的是可延迟本地化的 [UiText]（资源模板 + 原始参数）。这里保留原来的入口名，
 * 只负责把类型对上来，避免调用方与测试同时改动两套名字。
 */
internal object RemoteAiErrorMessages {
    fun serverMessage(
        code: Int,
        detail: String,
    ): UiText = AiFailureMessages.serverMessage(code, detail)

    fun describeNetworkFailure(e: Exception): UiText = AiFailureMessages.describeNetworkFailure(e)
}
