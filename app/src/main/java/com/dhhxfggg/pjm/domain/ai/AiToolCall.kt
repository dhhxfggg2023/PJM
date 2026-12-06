package com.dhhxfggg.pjm.domain.ai

/**
 * 模型提出的工具调用。
 *
 * 这是**提议**，不是执行：是否真的执行由闸门（PolicyGate）裁决。
 * 放在顶层而不是某个提供方内部 —— 提供方可以有多种，提议的类型必须共用，
 * 否则每接一个提供方就要在调用方多加一次分支。
 *
 * @property id 调用标识，回传给模型用于对应结果
 * @property name 工具名，对应 AiToolRegistry 里的注册名
 * @property arguments 参数，JSON 文本
 */
data class AiToolCall(
    /** 调用标识 */
    val id: String = "",
    /** 工具名 */
    val name: String,
    /** 参数（JSON 文本） */
    val arguments: String = "",
)
