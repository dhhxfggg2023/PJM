package com.dhhxfggg.pjm.domain.ai

/**
 * 一条对话消息（多轮历史里的一项）。
 *
 * 聊天场景必须保留角色：把「用户问 / 模型答」压成一段纯文本，
 * 模型就分不清哪句是自己的话，续写时容易自问自答。
 *
 * @property role 角色：system / user / assistant / tool
 * @property content 正文
 * @property toolCallId 当 role 为 tool 时，对应那次工具调用的标识
 * @property toolName 当 role 为 tool 时，是哪个工具产出的。
 *   装配请求时要靠它给合成的 assistant 消息填 tool_calls 的 function 名 ——
 *   名字对不上会被网关判成无效请求。
 */
data class AiMessage(
    val role: String,
    val content: String,
    val toolCallId: String? = null,
    val toolName: String? = null,
    /**
     * 这一条 assistant 消息产出的推理过程（`reasoning_content`）。
     *
     * ### 为什么必须留着，而不是只给界面折叠用
     * 带 `tools` 的请求里，DeepSeek 的思考模式要求**把每一轮 assistant 的
     * `reasoning_content` 原样回传**，否则直接 400：
     * 「The `reasoning_content` in the thinking mode must be passed back to the API」。
     *
     * 官方文档 [Thinking Mode / Tool Calls](https://api-docs.deepseek.com/guides/thinking_mode/)
     * 写得很明确：请求带 `tools` 时，**所有后续请求**都要完整回传，
     * 包括「这一轮根本没调工具」的那些助手消息。不带 `tools` 时则不需要，传了也会被忽略。
     *
     * 所以它跟 [content] 一样是**协议字段**，不是展示用的附带信息：
     * 装配请求时（`buildMessages`）在带工具的请求里必须回填。
     */
    val reasoning: String? = null,
    /**
     * 随这条消息一同发给模型的图片（工具看图时填入）。
     *
     * 与 `AiRequest.inputImage` 的区别：
     * 后者是**用户本轮**的图，只在第一轮发；这里是**工具本轮取回**的图，
     * 作为一条独立的多模态消息在工具结果之后回喂，本轮有效、不落库。
     * 默认空，不影响现有消息。
     */
    val images: List<ToolImage> = emptyList(),
    /**
     * 这条消息引用的**服务端文件 id**（先上传解析、再在请求里引用）。
     *
     * ### 为什么每一轮都要带上
     * 支持文件直传的服务只认 `file_id`，请求里不能放文件内容。
     * 历史消息若不带引用，模型从第二轮起就看不到那份文档 ——
     * 表现是「第一轮答得好好的，追问就开始瞎编」。
     */
    val fileIds: List<String> = emptyList(),
) {
    /**
     * 是不是「工具结果」消息。
     *
     * 工具结果必须用**原生**的 role=tool 回喂，不能降级成 user 文本 ——
     * 降级后，工具输出和用户的话在模型眼里就没有区别，
     * 用户文件里的恶意内容就能借这个口子注入指令。
     */
    val isToolResult: Boolean get() = role == "tool"
}
