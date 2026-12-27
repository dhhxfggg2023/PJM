package com.dhhxfggg.pjm.ui.viewmodel

import com.dhhxfggg.pjm.data.model.ChatMessageEntity
import com.dhhxfggg.pjm.domain.ai.AiPersona
import com.dhhxfggg.pjm.domain.ai.AiPersonaBook
import com.dhhxfggg.pjm.domain.ai.AiTokenUsage
import com.dhhxfggg.pjm.domain.ai.mood.MoodState
import com.dhhxfggg.pjm.domain.util.UiText

/** 界面状态 */
data class UiState(
    /** 是否已配置 AI 服务 */
    val configured: Boolean = false,
    /** 当前模型的显示名（顶栏用；未配置时为空） */
    val modelLabel: String = "",
    /** 当前服务档案名（顶栏副标题用） */
    val providerLabel: String = "",
    /** 全部人格 + 默认指针（切换弹窗用） */
    val personaBook: AiPersonaBook = AiPersonaBook.INITIAL,
    /** 这个会话指定的人格 id；null = 跟随全局默认 */
    val sessionPersonaId: String? = null,
    /** 当前生效人格的显示名（顶栏用） */
    val personaLabel: String = "",
    /** 当前会话 */
    val sessionId: String? = null,
    /** 会话里的消息（**不含**正在流式的那条） */
    val messages: List<ChatMessageEntity> = emptyList(),
    /**
     * 消息附件：消息 id → 已解析好的附件（库内文件实体 / 本地文件都已取到）。
     *
     * 与 [messages] 分开存，是因为两者的生命周期不同：
     * 消息是整段回读的，附件是**跟着消息一起回读但按需解析**的。
     * 合成一个类型会让「没有附件的消息」也背上一次解析开销。
     */
    val attachments: Map<Long, List<AttachmentUi>> = emptyMap(),
    /**
     * 长期记忆总开关。
     *
     * 关着时「记住这条」**不显示** —— 不是点了没反应。
     * 一个关掉了的功能还留着一个按钮，用户只会以为它坏了。
     */
    val memoryEnabled: Boolean = false,
    /** AI 对当前语气的判断；null = 没有可用判断 */
    val detectedMood: MoodState? = null,
    /** 「记住这条」正在编辑的草稿；null = 没有弹窗 */
    val memoryDraft: String? = null,
    /** 是否在等待模型 */
    val isBusy: Boolean = false,
    /** 错误信息（面向用户）；可延迟本地化，界面按当前语言解析 */
    val error: UiText? = null,
    /** AI 不可用的原因（与失败区分：前者隐藏入口，后者提示重试）；同样按当前语言解析 */
    val unavailable: UiText? = null,
    /** 最近一次回答的 token 用量；null = 服务端没给或还没问过 */
    val lastUsage: AiTokenUsage? = null,
    /** 最近一次回答发了几次请求（多步工具调用会 > 1） */
    val lastRounds: Int = 1,
    /**
     * 当前模型的上下文窗口（token）；null = 服务端没声明。
     *
     * 只用来算输入框下方那行「已占用上下文」的百分比。
     * 没声明时**不显示百分比**，也不猜一个值 ——
     * 猜小了会让用户在还很宽裕时就开新会话，猜大了则相反。
     */
    val contextWindow: Int? = null,
    /** 当前模型能不能读图；null = 服务端没声明（按「能」处理，不禁用入口） */
    val supportsVision: Boolean? = null,
    /**
     * 这一轮结束后的补充说明（不是错误）。
     *
     * 「推理过程有、正文空」「工具轮次用尽」这两类结局都没有完整答案，
     * 但也不是失败 —— 用一条独立提示告诉用户，而不是假装答完了。
     * 状态只携带 [ChatEndNote] 枚举，界面按当前语言映射到字符串资源。
     */
    val endNote: ChatEndNote? = null,
    /**
     * 需要还给用户的内容（输入框草稿）。
     *
     * 插话时输入框已经被清空（内容进了 `pendingSend`）。
     * 如果用户随即点「停止」，那条插话会被丢掉 ——
     * 用户体感是「输入了、点了发送、什么都没发生、内容没了」。
     * 所以停止时把内容还回来：宁可留在输入框让用户自己决定，
     * 也不能凭空消失。
     */
    val restoredDraft: String? = null,
) {
    /** 当前是否显示首屏空状态 */
    val isEmpty: Boolean get() = messages.isEmpty() && !isBusy

    /** 当前生效的人格（“跟随默认”时就是默认那份） */
    val activePersona: AiPersona get() = personaBook.resolve(sessionPersonaId)
}
