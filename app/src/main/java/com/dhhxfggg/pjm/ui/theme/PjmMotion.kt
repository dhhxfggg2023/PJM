package com.dhhxfggg.pjm.ui.theme

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween

/**
 * 动画规范的唯一出处。
 *
 * ### 为什么需要这个文件
 * 全应用已经有不少「好看」的动效，但它们的好处是**散的**：
 * 底栏胶囊用 `spring(StiffnessMediumLow, DampingRatioNoBouncy)` + 200ms 颜色补间，
 * 页面转场用 220ms 位移，别处又冒出 160/85/120ms 各写各的。
 * 结果是「有些地方很顺、有些地方很生硬」，而用户说不清差在哪 ——
 * 和间距、圆角一样，这是**一致性**问题，不是单点手艺问题。
 *
 * ### 运动语言（从底栏胶囊提炼，不是新发明）
 * 1. **不弹**：全部用 `DampingRatioNoBouncy`。弹性回弹在聊天/阅读这种长文本界面里
 *    会让人以为内容在抖，而不是在响应。
 * 2. **位置用弹簧，颜色用补间**：位置变化要「跟手且有惯性」，颜色变化要「稳、不跳」。
 * 3. **快**：颜色 200ms，进出 220ms。超过 300ms 的操作反馈会被感知成「卡」。
 *
 * 新增动效时引用这里，不要写裸的时长与弹簧参数。
 */
object PjmMotion {
    /**
     * 选中态推进（胶囊、chip、开关的滑块）。
     *
     * 中低刚度 + 无阻尼回弹：起步不突兀、停下不越过目标。
     * 这是底栏胶囊当前的参数，直接搬过来复用。
     */
    fun <T> selection(): FiniteAnimationSpec<T> =
        spring(
            stiffness = Spring.StiffnessMediumLow,
            dampingRatio = Spring.DampingRatioNoBouncy,
        )

    /** 颜色过渡：默认 200ms，足够被看见又不拖慢点击反馈 */
    fun <T> color(durationMillis: Int = COLOR_MS): FiniteAnimationSpec<T> = tween(durationMillis = durationMillis)

    /** 进入/退出（页面、抽屉、弹层）：220ms */
    fun <T> enter(): FiniteAnimationSpec<T> = tween(durationMillis = ENTER_MS)

    /** 与 [enter] 成对的退出，比进入略快，让「退」感觉更干脆 */
    fun <T> exit(): FiniteAnimationSpec<T> = tween(durationMillis = EXIT_MS)

    /**
     * 高光/强调动效（按钮按下、危险操作确认）。
     *
     * 比 [selection] 更短、更软：这类反馈要的是「碰一下有回应」，
     * 不是「滑到位」。阻尼比略高于 1，确保完全不越过。
     */
    fun <T> expressive(): FiniteAnimationSpec<T> = spring(stiffness = Spring.StiffnessMedium, dampingRatio = 1f)

    /** 颜色补间时长 */
    const val COLOR_MS = 200

    /** 进入时长（与页面转场保持一致） */
    const val ENTER_MS = 220

    /** 退出时长 */
    const val EXIT_MS = 160
}
