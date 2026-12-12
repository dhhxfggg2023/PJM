package com.dhhxfggg.pjm.domain.util

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 全局应用内提示总线：后台服务把「需要让用户知道的事」投进来，界面渲染成自绘提示条。
 *
 * ### 为什么不用系统通知 / 系统 Toast
 * 它们的字体、圆角、配色都不受应用主题控制，在一套玻璃拟态界面里格格不入；
 * 而这些提醒（原文件删不掉、接管受限、自动用了保存的密码）都是一次性告知，
 * 没有留在通知栏回顾的价值。
 *
 * ### 应用内提示是本项目**唯一**的提醒通道
 * 全应用不再发任何系统通知：前台服务（接管观察、音频播放、入库/加密）都已改为
 * 不带通知的实现，因为系统会把前台服务通知的渠道重要性强制提到 LOW，
 * 「前台服务但不显示通知」在 Android 上做不到（详见 `TakeoverWatcher` 的说明）。
 * 所以这里不是「通知的替代品」，而是**唯一的**用户可见提醒方式。
 *
 * ### 优先级
 * 提示是「覆盖式」的：后到的直接替换当前那条。但通用汇总（「导入完成：成功 1」）
 * 会在关键提示（「已用保存的密码解压」）之后到达并把它顶掉，用户就错过了真正重要的信息。
 * 因此带优先级：高优先级提示在展示期内不会被低优先级顶替。
 */
object AppNoticeBus {
    /** 提示语气，与 UI 层的 PjmNoticeTone 对应 */
    enum class Tone { Info, Success, Warning }

    /**
     * 提示优先级。
     *
     * 数值越大越重要；低优先级无法顶替仍在展示期的高优先级提示。
     */
    enum class Priority(
        val rank: Int,
    ) {
        /** 通用结果汇总，谁都能顶替 */
        Normal(0),

        /** 需要用户留意的行为变化（如自动套用了保存的密码） */
        Important(1),
    }

    /** 一条待展示的提示 */
    data class Notice(
        val title: String,
        val detail: String? = null,
        val tone: Tone = Tone.Info,
        val durationMs: Long = NORMAL_DURATION_MS,
        val priority: Priority = Priority.Normal,
        /**
         * 投递时刻。
         *
         * 应用内提示没有过期机制时，后台凌晨投递的「接管受限」会被保留到用户
         * 第二天打开 App 时原样弹出 —— 内容是过时的（#93）。
         * 带上投递时刻，界面侧可以丢弃超过 [MAX_NOTICE_AGE_MS] 的提示。
         */
        val createdAt: Long = System.currentTimeMillis(),
        /**
         * 这条提示关联的「待重试删除」文件 URI。仅删除失败提示会填，
         * 界面消费时据此提供重试入口；其余提示留空，不影响任何现有构造点。
         */
        val failedUris: List<String> = emptyList(),
    )

    /**
     * 提示的最长有效期：超过这个年龄就不再展示。
     *
     * 取 10 分钟：足够覆盖「用户正在用 App 时后台任务投递的提醒」，
     * 又不会把隔夜的旧消息留到第二天。
     */
    const val MAX_NOTICE_AGE_MS = 10 * 60 * 1000L

    /**
     * 通用提示的停留时长。
     *
     * ### 为什么从 3200ms 缩到 2000ms
     * 提示条悬在页面顶部，正好压住顶栏与第一行内容。3 秒以上时用户会明显感到
     * 「想点的东西被挡住了」，而这类提示（「已导出」「已删除 3 个」）的信息量
     * 一眼就能读完 —— 多留的时间只是在挡路。
     *
     * 需要更久才能读完的（带明细、带重试入口）由调用方显式传更长的值，
     * 不靠把默认值调大来兜底。
     */
    const val NORMAL_DURATION_MS = 2000L

    /** 警告类提示的停留时长：比通用提示多 600ms，因为要读的信息通常更长 */
    const val WARNING_DURATION_MS = 2600L

    /** 这条提示是否已经过期 */
    fun isExpired(
        notice: Notice,
        now: Long = System.currentTimeMillis(),
    ): Boolean = now - notice.createdAt > MAX_NOTICE_AGE_MS

    private val _current = MutableStateFlow<Notice?>(null)

    /** 当前待展示的提示；界面消费后应调用 [consume] 清空 */
    val current = _current.asStateFlow()

    /** 当前提示应当展示到什么时候（用于判断是否允许被低优先级顶替） */
    @Volatile
    private var visibleUntilMs: Long = 0L

    /**
     * 重要提示的保护窗口截止时间。
     *
     * 与 [visibleUntilMs] 分开维护的关键原因：界面一取走提示就会 [consume] 清空当前值，
     * 但「这段时间内别再拿通用汇总盖掉它」还需要继续生效。
     * 早期把两者合成一个变量，结果自动密码提示刚显示就被「导入完成」顶掉。
     */
    @Volatile
    private var importantUntilMs: Long = 0L

    /**
     * 投递一条提示。
     *
     * 高优先级可以顶替任何提示；低优先级只在当前提示已过展示期时才生效。
     */
    fun post(notice: Notice) {
        val now = System.currentTimeMillis()
        // 过期提示直接丢弃：后台投递的旧消息不该在用户第二天打开 App 时原样弹出（#93）
        if (isExpired(notice, now)) return
        // 保护窗口内的通用提示直接丢弃：它只是「成功 N 个」这类汇总，
        // 顶掉「密码被自动套用」会让用户彻底错过那条关键信息。
        if (notice.priority == Priority.Normal && now < importantUntilMs) return
        _current.value = notice
        visibleUntilMs = now + notice.durationMs
        if (notice.priority == Priority.Important) {
            importantUntilMs = now + notice.durationMs
        }
    }

    /** 普通告知 */
    fun info(
        title: String,
        detail: String? = null,
    ) = post(Notice(title = title, detail = detail, tone = Tone.Info))

    /** 操作成功 */
    fun success(
        title: String,
        detail: String? = null,
    ) = post(Notice(title = title, detail = detail, tone = Tone.Success))

    /** 需要用户注意的失败或风险 */
    fun warning(
        title: String,
        detail: String? = null,
    ) = post(Notice(title = title, detail = detail, tone = Tone.Warning, durationMs = WARNING_DURATION_MS))

    /** 界面处理完当前提示后清空，避免重组时重复显示 */
    fun consume(notice: Notice?) {
        // 只清「当前值」，不动 importantUntilMs：保护窗口要继续有效，
        // 否则紧随其后的通用汇总会立刻把这条重要提示覆盖掉。
        if (notice != null && _current.value === notice) {
            _current.value = null
            visibleUntilMs = 0L
        }
    }

    /**
     * 取当前提示；已过期的直接丢弃并返回 null。
     *
     * 界面用这个取提示，而不是直接读 [current]：
     * 过期的后台消息不该在用户打开 App 时原样弹出（#93）。
     */
    fun currentOrNull(): Notice? {
        val notice = _current.value ?: return null
        if (isExpired(notice)) {
            _current.value = null
            visibleUntilMs = 0L
            return null
        }
        return notice
    }

    /** 清空（退出界面等场景） */
    fun clear() {
        _current.value = null
        visibleUntilMs = 0L
        importantUntilMs = 0L
    }
}
