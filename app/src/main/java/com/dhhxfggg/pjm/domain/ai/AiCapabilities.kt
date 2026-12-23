package com.dhhxfggg.pjm.domain.ai

import com.dhhxfggg.pjm.domain.util.UiText

/**
 * AI 能力的可用性。
 *
 * 分三档而不是「有/无」：端侧推理与远端推理对用户的隐私含义完全不同，
 * 「本机跑」与「发到服务器」必须在界面上能分开表述。
 */
enum class AiAvailability {
    /** 没有任何可用的 AI 提供方（默认状态） */
    UNAVAILABLE,

    /** 设备本地推理：数据不出设备（Android 原生 AI，如 AICore / ML Kit GenAI） */
    ON_DEVICE,

    /** 远端推理：需要网络与后端服务，数据会离开设备 */
    REMOTE,
}

/**
 * AI 提供方的能力快照。
 *
 * @property availability 可用性分档
 * @property providerId 实际提供方的标识；不可用时为 null
 * @property reason 不可用的原因（只描述状态，不含任何用户数据）：
 *   宿主原因指向字符串资源，插件/外部原文原样透传；界面按当前语言解析后展示。
 */
data class AiCapabilities(
    val availability: AiAvailability = AiAvailability.UNAVAILABLE,
    val providerId: String? = null,
    val reason: UiText? = null,
) {
    /** 是否存在可用的提供方 */
    val isAvailable: Boolean get() = availability != AiAvailability.UNAVAILABLE
}
