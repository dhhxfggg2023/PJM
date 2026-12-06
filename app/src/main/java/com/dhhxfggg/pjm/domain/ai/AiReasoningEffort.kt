package com.dhhxfggg.pjm.domain.ai

/**
 * 思考强度（OpenAI 兼容协议的 `reasoning_effort`）。
 *
 * ### 为什么需要它
 * 推理模型「想多久」直接决定答案质量与耗时/费用 ——
 * 问「资源柜里有哪些文件」时满格思考纯属浪费，
 * 问「帮我分析这些日志」时思考太浅又给不出结论。
 * 所以它必须是**可调**的，而不是让用户去改 JSON。
 *
 * ### 取值来自 AstrBot 的 `custom_extra_body` 模板
 * 那边把 `reasoning_effort` 定义成带选项的枚举：
 * `none / low / medium / high / xhigh / max / ultra`。
 * 本项目照抄这份取值表。
 *
 * ### 注意：各家支持程度不同
 * **不同模型支持的档位不一样**，多传一档可能直接被服务端拒（400）。
 * 所以界面上必须写明这一点，并且默认**不传**这个参数 ——
 * 不传时由服务端用自己的默认值，最稳。
 *
 * ### 特殊：Ollama
 * Ollama 的 OpenAI 兼容端点把 `reasoning_effort=none` 映射成 `think=false`。
 * 所以对 Ollama 来说 [NONE] 就是「关掉思考」。
 */
enum class AiReasoningEffort(
    /** 发给服务端的取值 */
    val wire: String,
) {
    /** 不思考 */
    NONE("none"),

    /** 轻微思考 */
    LOW("low"),

    /** 中等思考 */
    MEDIUM("medium"),

    /** 较多思考 */
    HIGH("high"),

    /** 深度思考（部分厂商叫 xhigh） */
    XHIGH("xhigh"),

    /** 最大思考 */
    MAX("max"),

    /** 超 maximum（少数厂商支持） */
    ULTRA("ultra"),

    ;

    companion object {
        /**
         * 默认**不发送**这个参数。
         *
         * 不传时服务端用自己���默认值 —— 那是最不会出错的选择。
         */
        val DEFAULT: AiReasoningEffort? = null

        /** 按 wire 值解析；认不出就返回 null（等价于「不传」） */
        fun fromWire(value: String?): AiReasoningEffort? {
            val normalized = value?.trim()?.lowercase() ?: return null
            return entries.firstOrNull { it.wire == normalized }
        }
    }
}
