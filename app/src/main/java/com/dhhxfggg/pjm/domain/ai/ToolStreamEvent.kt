package com.dhhxfggg.pjm.domain.ai

/** 工具执行的实时事件（供聊天页逐条显示进度，不等整轮结束） */
sealed interface ToolStreamEvent {
    data class Started(
        val toolName: String,
    ) : ToolStreamEvent

    data class Finished(
        val toolName: String,
        val status: String,
    ) : ToolStreamEvent
}
