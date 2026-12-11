package com.dhhxfggg.pjm.debug

import android.content.Context

/**
 * release 变体的空实现。
 *
 * 正式包不该带「内置模拟对话」这段能力，也不该在启动时往数据库里写任何东西。
 * 用同一签名在两个变体里各放一份实现，编译期就决定了包里有什么：
 * release 产物里既没有 `DebugChatSimulator`，也没有它写的那些数据。
 *
 * 这个文件存在的唯一原因是让调用点（`MainApplication`）在两种变体下都能编译。
 */
object DebugChatSimEntry {
    @Suppress("UNUSED_PARAMETER", "EmptyFunctionBlock")
    fun seedIfNeeded(context: Context) {
        // 正式版什么都不做
    }
}
