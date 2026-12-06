package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.ui.navigation.frameLabelOf
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 慢帧日志标签的渲染。
 *
 * ### 为什么要专门测它
 * 真机日志里出现过这条：
 * ```
 * [T] [main] Frame: 慢帧 file_viewer/{category}?sizeMin={sizeMin}&sizeMax={sizeMax}: 7 次, 最慢 149ms
 * ```
 * 它读的是**路由模板**，不是实际路由。表现上是「日志里参数没填」，
 * 但参数其实是填了的（在 `arguments` 里）—— 也就是说这条诊断日志
 * 一直在报告一个不存在的问题，把排查引向错误方向（AI 读日志时就被误导了）。
 *
 * 这类问题只在日志里现形、不影响功能，所以只能靠测试守住。
 */
class FrameLabelTest {
    @Test
    fun routeWithoutPlaceholdersIsReturnedAsIs() {
        assertEquals("main", frameLabelOf("main") { null })
        assertEquals("settings", frameLabelOf("settings") { null })
    }

    @Test
    fun placeholdersAreReplacedWithActualArguments() {
        val args = mapOf("category" to "图片库", "sizeMin" to "1024", "sizeMax" to "4096")
        assertEquals(
            "file_viewer/图片库?sizeMin=1024&sizeMax=4096",
            frameLabelOf("file_viewer/{category}?sizeMin={sizeMin}&sizeMax={sizeMax}") { args[it] },
        )
    }

    @Test
    fun missingArgumentKeepsPlaceholderInsteadOfFakingAValue() {
        // 可选参数没传时保留占位符：这是**真实信息**（这个参数确实没有值），
        // 比填一个空串伪装成完整路由诚实。
        val args = mapOf("category" to "视频库")
        assertEquals(
            "file_viewer/视频库?sizeMin={sizeMin}&sizeMax={sizeMax}",
            frameLabelOf("file_viewer/{category}?sizeMin={sizeMin}&sizeMax={sizeMax}") { args[it] },
        )
    }

    @Test
    fun emptyArgumentValueIsUsedAsIs() {
        // 参数**存在但为空串**与「参数不存在」是两件事：
        // 前者说明导航确实传了这个值（只是空的），不该退回占位符。
        assertEquals(
            "media_detail/",
            frameLabelOf("media_detail/{relativePath}") { if (it == "relativePath") "" else null },
        )
    }

    @Test
    fun nullRouteYieldsEmptyLabel() {
        assertEquals("", frameLabelOf(null) { null })
    }

    @Test
    fun valueContainingBracesIsNotReplacedAgain() {
        // 参数值本身带花括号（文件名里真有这种）时不能再被当成占位符替换一次：
        // replace 是一次遍历，替换进去的内容不会被重新扫描。
        assertEquals(
            "media_detail/a{b}.txt",
            frameLabelOf("media_detail/{relativePath}") { if (it == "relativePath") "a{b}.txt" else null },
        )
    }
}
