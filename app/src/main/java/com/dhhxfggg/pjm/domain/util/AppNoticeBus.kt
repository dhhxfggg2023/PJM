package com.dhhxfggg.pjm.domain.util

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 全局应用内提示总线：后台服务把「需要让用户知道的事」投进来，界面渲染成自绘提示条。
 *
 * ### 为什么不用系统通知
 * 系统通知的字体、圆角、配色都不受应用主题控制，在一套玻璃拟态界面里格格不入；
 * 而这些提醒（原文件删不掉、接管受限、自动用了保存的密码）都是一次性告知，
 * 没有留在通知栏回顾的价值。
 *
 * ### 唯一例外：前台服务通知
 * [com.dhhxfggg.pjm.domain.service.VaultService] 的常驻进度通知必须保留 ——
 * Android 规定 startForeground 必须携带通知，去掉会被系统立即杀进程。
 * 那是平台契约，不是样式选择。
 *
 * ### 界面不在前台时
 * 提示进 [pending]，等界面恢复时一次性取出显示，不会丢。
 */
object AppNoticeBus {
    /** 提示语气，与 UI 层的 PjmNoticeTone 对应 */
    enum class Tone { Info, Success, Warning }

    /** 一条待展示的提示 */
    data class Notice(
        val title: String,
        val detail: String? = null,
        val tone: Tone = Tone.Info,
        val durationMs: Long = 3200L,
    )

    private val _current = MutableStateFlow<Notice?>(null)

    /** 当前待展示的提示；界面消费后应调用 [consume] 清空 */
    val current = _current.asStateFlow()

    private val pending = ArrayDeque<Notice>()

    /**
     * 投递一条提示。
     *
     * 同一时刻只展示一条：直接覆盖。这些提示都是「刚刚发生了一件事」，
     * 排队展示过时的提醒没有意义。
     */
    fun post(notice: Notice) {
        _current.value = notice
    }

    /** 界面处理完当前提示后清空，避免重组时重复显示 */
    fun consume(notice: Notice?) {
        if (notice != null && _current.value === notice) _current.value = null
    }

    /** 清空（退出界面等场景） */
    fun clear() {
        _current.value = null
        pending.clear()
    }
}
