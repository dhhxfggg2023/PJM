package com.dhhxfggg.pjm.domain.plugin.ipc;

/** SSE 流式事件跨进程监听：返回值与 PjmStreamSink.onEvent 一致（{"ok":true,"done":...}） */
interface IPjmSseListener {
    String onEvent(String eventName, String dataJson);
}
