package com.dhhxfggg.pjm.ui.viewmodel

import com.dhhxfggg.pjm.domain.ai.ToolStreamEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 一轮发送期间实时流：思考增量与工具事件。
 * 与正文 [ChatViewModel.streaming] 分开，token 到达只重组对应气泡。
 */
internal class LiveStreamState {
    private val _reasoning = MutableStateFlow("")
    val reasoning: StateFlow<String> = _reasoning.asStateFlow()

    private val _toolEvents = MutableStateFlow<List<ToolStreamEvent>>(emptyList())
    val toolEvents: StateFlow<List<ToolStreamEvent>> = _toolEvents.asStateFlow()

    fun start() {
        _reasoning.value = ""
        _toolEvents.value = emptyList()
    }

    fun addReasoning(delta: String) {
        if (delta.isNotEmpty()) _reasoning.value += delta
    }

    fun addToolEvent(event: ToolStreamEvent) {
        _toolEvents.value = _toolEvents.value + event
    }
}
