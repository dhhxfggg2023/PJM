package com.dhhxfggg.pjm

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 预测性返回手势的守卫。
 *
 * ### 防的是什么
 * navigation-compose 2.10.2 起，预测性返回转场有**独立默认值**（Material 的
 * fadeIn + scaleOut(0.7f)）。只在 NavHost 里写 popEnter/popExit 时，
 * 点左上角箭头是左右滑、拖边缘手势却是整页缩小淡出 —— 同一个「返回」两种观感。
 *
 * 这曾反复发生：补上两个 predictive 参数后，IDE 的分析器（用陈旧索引）
 * 会误报「No parameter with name predictivePopEnterTransition」，
 * 照着删掉就又把 bug 带回来，而编译/单测全绿，没有任何反馈。
 * Gradle 用真实 classpath 编译是权威判定，IDE 红波浪不是。
 *
 * 所以这里断言的是**配置的存在性**：两个参数必须在，且用正确的
 * receiver-lambda 形式（`= {`，不是 `= { _ ->`）。
 */
class NavPredictiveBackGuardTest {
    @Test
    fun navHost_declaresPredictiveBackTransitions() {
        val source = File("src/main/java/com/dhhxfggg/pjm/ui/navigation/Navigation.kt").readText(Charsets.UTF_8)
        assertTrue(
            "NavHost 必须声明 predictivePopEnterTransition，否则手势返回会走 Material 默认的缩小淡出",
            source.contains("predictivePopEnterTransition = {"),
        )
        assertTrue(
            "NavHost 必须声明 predictivePopExitTransition，否则手势返回会走 Material 默认的缩小淡出",
            source.contains("predictivePopExitTransition = {"),
        )
    }

    @Test
    fun predictiveTransitionsAreNotWrittenWithExplicitParameters() {
        val source = File("src/main/java/com/dhhxfggg/pjm/ui/navigation/Navigation.kt").readText(Charsets.UTF_8)
        // 历史踩坑：写成 `= { _, _ ->` 或 `= { _ ->` 时，IDE 与编译器都会给出
        // 一连串误导性错误（参数不存在 / initialState 未解析 / composable 未解析），
        // 正确形态是无参 receiver lambda `= {`。
        assertTrue(
            "predictivePop* 必须是 receiver lambda，不能带显式参数",
            !Regex("predictivePop(Enter|Exit)Transition\\s*=\\s*\\{\\s*_").containsMatchIn(source),
        )
    }
}
