package com.dhhxfggg.pjm

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 聊天页底部让位的守卫。
 *
 * ### 防的是什么
 * 上一版是 `padding(bottom = if (imeVisible) 0.dp else bottomPadding)` 再叠一个 `imePadding()`。
 * `WindowInsets.isImeVisible` 在整个收起动画期间**一直是 true**，动画结束才翻成 false，
 * 而 ime 的 inset 是跟着动画连续变小的 —— 两件事错开之后：输入框先跟着键盘滑到屏幕最底下
 * （这时底栏留白仍是 0），最后一帧 bottomPadding 才补上、把它抬起一截。
 * 真机上的观感就是「键盘下降，输入框下降很多然后回弹」。
 *
 * 现在必须是「ime 的 inset 与底栏留白取并集」，并且在布局阶段求值 ——
 * 两者的变化都发生在同一帧序列里，中间不会出现任何一帧陷下去。
 *
 * ### 为什么是配置守卫而不是行为测试
 * 这是 IME 动画期间逐帧的时序问题，Robolectric 里没有真实键盘动画可驱动。
 * 守的是「别再退回布尔量切换」这个形态；真正修好与否只能在真机上看。
 */
class ChatImeInsetGuardTest {
    private val source: String by lazy {
        val file = File("src/main/java/com/dhhxfggg/pjm/ui/screen/chat/ChatScreen.kt")
        assertTrue("找不到被守卫的源文件：${file.absolutePath}", file.isFile)
        file.readText(Charsets.UTF_8)
    }

    @Test
    fun bottomInsetIsUnionOfImeAndRestingPadding() {
        assertTrue(
            "底部让位必须用 WindowInsets.ime.union(...)：键盘高度与底栏留白取大者",
            source.contains("WindowInsets.ime.union("),
        )
        assertTrue(
            "必须用 windowInsetsPadding 在布局阶段求值，不要把 inset 读进组合再算成 Dp",
            source.contains("windowInsetsPadding(WindowInsets.ime.union("),
        )
    }

    @Test
    fun bottomPaddingIsNotToggledByImeVisibility() {
        assertTrue(
            "键盘是否可见不能再用布尔量切换底部内边距（那正是回弹的来源）",
            !source.contains("padding(bottom = if (imeVisible)"),
        )
        assertTrue(
            "也不许再用 imePadding() 与条件内边距叠加",
            !source.contains(".imePadding()"),
        )
    }
}
