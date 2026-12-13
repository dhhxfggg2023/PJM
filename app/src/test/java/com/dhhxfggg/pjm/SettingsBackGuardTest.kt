package com.dhhxfggg.pjm

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 设置页返回层级的守卫。
 *
 * ### 防的是什么
 * 设置页有两层返回：二级页 → 设置首页、模型/人格详情 → 列表。
 * 曾经 PredictiveBackHandler 在手势提交时直接 `currentPage = null`，绕开
 * goBackOneLevel；详情页返回时 hasInnerLevel 变化又会让 handler 在手势中途重建，
 * 同一次返回被处理两次 —— 用户看到「连跳两级、回不到上一级」。
 *
 * ### 为什么按花括号取块，而不是按注释切片
 * 上一版用 `substringBefore("// 资源加载")` 圈定 PredictiveBackHandler 的范围。
 * 那只是一条普通注释：谁改一行注释、或把它挪到别处，切片就落到空串，
 * 几条断言全对着空字符串成立 —— 测试仍然绿，守卫已经失效。
 * 守卫失效时必须**报错**，所以这里改成：找到锚点 → 从它后面第一个 `{` 起做花括号配对，
 * 锚点找不到直接判失败。
 *
 * ### 它守什么、不守什么
 * 这是**源码级配置守卫**，不是行为测试：它拦的是「有人把这个配置删掉」，
 * 不是「这段逻辑跑起来对不对」。手势返回的真实动效无法在 Robolectric 里可靠驱动。
 *
 * 改这里的断言前先读 `app/src/main/java/com/dhhxfggg/pjm/ui/screen/SettingsScreen.kt`
 * 的实际实现，别照着本文件的描述改代码。
 */
class SettingsBackGuardTest {
    private val source: String by lazy {
        val file = File("src/main/java/com/dhhxfggg/pjm/ui/screen/SettingsScreen.kt")
        assertTrue("找不到被守卫的源文件：${file.absolutePath}", file.isFile)
        file.readText(Charsets.UTF_8)
    }

    /** PredictiveBackHandler 的 lambda 体 */
    private val predictiveBlock: String by lazy { blockAfter("PredictiveBackHandler(enabled") }

    /** goBackOneLevel 的 lambda 体（返回层级的唯一裁决处） */
    private val goBackBlock: String by lazy { blockAfter("val goBackOneLevel") }

    @Test
    fun predictiveCommit_goesThroughGoBackOneLevel() {
        assertTrue("必须保留统一的 goBackOneLevel", source.contains("val goBackOneLevel"))
        assertTrue(
            "手势提交必须走统一的退栈 lambda（不能裸改 currentPage）",
            predictiveBlock.contains("goBackOnCommit()"),
        )
        assertTrue(
            "必须用 rememberUpdatedState 锁定最新的退栈 lambda，避免捕获过期状态连跳",
            source.contains("rememberUpdatedState(goBackOneLevel)"),
        )
    }

    @Test
    fun cancellationIsRethrown() {
        assertTrue(
            "手势取消必须 rethrow CancellationException，否则系统会补发返回造成连跳",
            predictiveBlock.contains("throw cancel"),
        )
    }

    @Test
    fun subPagesReturnThroughTheirParent() {
        // AI 子页从 2 个变成 7 个之后，返回不能再靠一条写死的
        // currentPage = SettingsPage.Ai：每加一个子页就要记得改这里一次。
        // 统一走 settingsPageParent 之后，层级表是唯一事实来源。
        assertTrue(
            "所有子页都必须按 settingsPageParent 退回父页面，不能写死某一页",
            goBackBlock.contains("settingsPageParent(page)"),
        )
        assertTrue(
            "不要恢复写死的 currentPage = SettingsPage.Ai 分支；新增子页会漏掉",
            !goBackBlock.contains("currentPage = SettingsPage.Ai"),
        )
    }

    @Test
    fun deeperPagesLeaveThroughTheirParent() {
        assertTrue(
            "比二级更深的那一层（均衡器 → 音频播放）必须按 settingsPageParent 退回父页面；" +
                "只写 closePage() 会让它直接掉回设置首页，跨过中间那一层",
            goBackBlock.contains("settingsPageParent("),
        )
    }

    @Test
    fun noBareCurrentPageNullInPredictiveCommit() {
        // 只看代码部分：注释里提到 currentPage = null 是在解释历史，不算违规
        val offending =
            predictiveBlock
                .lineSequence()
                .map { it.substringBefore("//") }
                .filter { Regex("currentPage\\s*=\\s*null").containsMatchIn(it) }
                .toList()
        assertTrue(
            "predictive 提交不能裸写 currentPage = null（那会绕过层级裁决），命中：$offending",
            offending.isEmpty(),
        )
    }

    /**
     * 取 [anchor] 之后第一个 `{` 起、到与之配对的 `}` 为止的代码块。
     *
     * 跳过行注释、块注释、字符串（含三引号）与字符字面量，否则注释里一个 `{`
     * 就会让配对错位。锚点或代码块缺失一律抛 AssertionError —— 守卫本身失效时
     * 必须让测试红，而不是在空字符串上全绿。
     */
    private fun blockAfter(anchor: String): String {
        val anchorAt = source.indexOf(anchor)
        if (anchorAt < 0) {
            throw AssertionError("源文件里找不到锚点「$anchor」—— 守卫本身失效了，不能静默通过")
        }
        val open = source.indexOf('{', anchorAt)
        if (open < 0) throw AssertionError("锚点「$anchor」之后没有代码块")

        var depth = 0
        var i = open
        while (i < source.length) {
            val c = source[i]
            when {
                c == '"' -> {
                    i = endOfString(i)
                    continue
                }
                c == '\'' -> {
                    i = endOfCharLiteral(i)
                    continue
                }
                c == '/' && i + 1 < source.length && source[i + 1] == '/' -> {
                    i = endOfLineComment(i)
                    continue
                }
                c == '/' && i + 1 < source.length && source[i + 1] == '*' -> {
                    i = endOfBlockComment(i)
                    continue
                }
                c == '{' -> depth++
                c == '}' -> {
                    depth--
                    if (depth == 0) return source.substring(open, i + 1)
                }
            }
            i++
        }
        throw AssertionError("锚点「$anchor」的代码块没有闭合")
    }

    /** 返回字符串字面量结束后的下标（三引号字符串一并处理） */
    private fun endOfString(start: Int): Int {
        if (source.startsWith("\"\"\"", start)) {
            val close = source.indexOf("\"\"\"", start + 3)
            return if (close < 0) source.length else close + 3
        }
        var i = start + 1
        while (i < source.length) {
            when (source[i]) {
                '\\' -> i += 2
                '"' -> return i + 1
                else -> i++
            }
        }
        return source.length
    }

    /** 返回字符字面量结束后的下标 */
    private fun endOfCharLiteral(start: Int): Int {
        var i = start + 1
        while (i < source.length) {
            when (source[i]) {
                '\\' -> i += 2
                '\'' -> return i + 1
                else -> i++
            }
        }
        return source.length
    }

    private fun endOfLineComment(start: Int): Int {
        val newline = source.indexOf('\n', start)
        return if (newline < 0) source.length else newline
    }

    private fun endOfBlockComment(start: Int): Int {
        val close = source.indexOf("*/", start + 2)
        return if (close < 0) source.length else close + 2
    }
}
