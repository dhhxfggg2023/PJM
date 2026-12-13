package com.dhhxfggg.pjm.domain.ai

/**
 * OpenAI 兼容网关的请求形状梯度：从「全能力」到「最保守」。
 *
 * 单独成文件后，降级阶梯的数据形状与执行顺序（RemoteAiProvider）分开；
 * 这里只描述「有哪些档」，不负责发请求。
 */
internal object RemoteRequestVariants {
    data class Variant(
        /** 日志里用的名字，出问题时能看出是哪一档 */
        val label: String,
        val stream: Boolean,
        val withTools: Boolean,
        val withStreamOptions: Boolean,
        val withReasoning: Boolean,
        val withMaxTokens: Boolean,
    )

    val STREAM: List<Variant> =
        listOf(
            // 1. 全能力：工具 + 用量统计 + 思考强度 + 输出上限，流式
            Variant(
                label = "full",
                stream = true,
                withTools = true,
                withStreamOptions = true,
                withReasoning = true,
                withMaxTokens = true,
            ),
            // 2. 去掉工具清单：模型不支持函数调用时最常见的那次 400
            Variant(
                label = "no-tools",
                stream = true,
                withTools = false,
                withStreamOptions = true,
                withReasoning = true,
                withMaxTokens = true,
            ),
            // 3. 再去掉 stream_options：网关不认这个字段
            Variant(
                label = "no-stream-options",
                stream = true,
                withTools = false,
                withStreamOptions = false,
                withReasoning = true,
                withMaxTokens = true,
            ),
            // 4. 再去掉思考强度：模型不支持 reasoning_effort
            Variant(
                label = "no-reasoning",
                stream = true,
                withTools = false,
                withStreamOptions = false,
                withReasoning = false,
                withMaxTokens = true,
            ),
            // 5. 最保守的非流式：只留 model + messages
            Variant(
                label = "minimal-non-stream",
                stream = false,
                withTools = false,
                withStreamOptions = false,
                withReasoning = false,
                withMaxTokens = false,
            ),
        )
}
