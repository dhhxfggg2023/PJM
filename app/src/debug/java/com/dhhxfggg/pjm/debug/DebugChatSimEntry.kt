package com.dhhxfggg.pjm.debug

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 调试版：启动时跑一次「模拟对话」的写入。
 *
 * ### 为什么由应用启动时触发，而不是设置页里一个按钮
 * 这段数据的作用是「装上就能看」，不是「找到入口再点一下」。
 * 用户（以及后来接手的人）打开聊天页就该看到全部消息形态长什么样，
 * 而不是先知道有个隐藏按钮。
 *
 * ### 为什么用独立的 scope
 * 写入发生在 `Application.onCreate` 之后的一瞬间，那时没有任何界面协程可挂。
 * 用 `Dispatchers.IO` + `SupervisorJob`：写失败了也只影响这段模拟数据，
 * 不会把整个应用启动带崩（这也是为什么整个过程都在 runCatching 里）。
 */
object DebugChatSimEntry {
    fun seedIfNeeded(context: Context) {
        val app = context.applicationContext
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            DebugChatSimulator.seedOnce(app)
        }
    }
}
