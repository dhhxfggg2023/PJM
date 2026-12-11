package com.dhhxfggg.pjm.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

/**
 * AI 版块的文字放大倍数。
 *
 * ### 为什么单独一个，而不是复用全局 UI 缩放
 * 全局缩放（`Density`）会连卡片、图标、按钮、间距一起放大 —— 那是「整屏变大」。
 * 用户说「字太小」时通常只想让**读的内容**变大，按钮和卡片大小不变；
 * 两者混用会让界面在一次调整里同时变形两遍。
 *
 * ### 为什么用 CompositionLocal 而不是逐层传参
 * 需要它的地方很分散（正文渲染、气泡、错误行、输入框），
 * 而且都是**叶子组件**。逐层传一个 Float 会让每个中间层都被迫多一个参数，
 * 还容易漏 —— 漏一处就是「回答变大了、错误提示还是小的」。
 *
 * 默认 1f：预览、测试、以及没有包在 `AppTheme` 里的调用点都按设计稿原尺寸走。
 */
val LocalChatFontScale = staticCompositionLocalOf { 1f }

/** 允许的倍数范围。下限留一点余量（0.85），上限 1.6 —— 再大正文一屏只剩两行。 */
const val MIN_CHAT_FONT_SCALE = 0.85f

const val MAX_CHAT_FONT_SCALE = 1.6f

/**
 * 把偏好值夹到合法区间。
 *
 * 偏好文件是可以被手改的（也有旧版本写进来的野值），
 * 越界的倍数会让字号变成 0 或负数 —— 那是**布局测量阶段**的崩溃，
 * 堆栈指不到设置项。所以在读取侧就归一化。
 */
fun resolveChatFontScale(raw: Float): Float = if (raw.isFinite()) raw.coerceIn(MIN_CHAT_FONT_SCALE, MAX_CHAT_FONT_SCALE) else 1f

/**
 * 设计稿里的字号 → 用户设定下的实际字号。
 *
 * 行高按同一倍数缩放（调用点自己传两遍），保证字距与行距的比例不变 ——
 * 只放大字号会显得行间被压扁。
 */
@Composable
@ReadOnlyComposable
fun chatSp(base: Float): TextUnit = (base * LocalChatFontScale.current).sp
