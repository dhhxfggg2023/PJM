package com.dhhxfggg.pjm.ui.screen

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import com.dhhxfggg.pjm.ui.component.MarkdownBlock
import com.dhhxfggg.pjm.ui.component.MarkdownParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 在**后台线程**解析 Markdown，返回块列表。
 *
 * ### 为什么不能在组合期直接解析
 * CommonMark 的 `parse` 对 16KB 文档约 0.37ms、66KB 约 1.6ms（本机实测）。
 * 流式输出时每批 token 都要重解析一次 —— 放在组合期（主线程）就是**每帧掉一次帧**。
 *
 * 所以解析放到 `Dispatchers.Default`，解析完再回主线程更新状态。
 *
 * ### 为什么不能用 `produceState(initialValue = emptyList(), text)`
 * 这是实测出来的一个真实性能 bug（慢帧 266ms / 5 秒内 12 次）。
 *
 * `produceState` 的 `initialValue` 在 **key 每次变化时都会重新生效** ——
 * 也就是说流式输出期间每发布一次新文本（约 85ms 一次），
 * 状态先被重置成**空列表**，界面于是把整条消息画成空白（高度塌到 0），
 * 紧接着解析完成又变回完整内容（高度恢复）。
 *
 * 后果是 `LazyColumn` 每 85ms 就要经历一次「整条消息消失 → 重新出现」的
 * 高度剧变：测量、布局、滚动位置校正全部重算一遍。
 * 用户看到的是文字闪烁 + 列表抖动，日志里就是那一串慢帧。
 *
 * 正确做法是把「上一次解析结果」**留在原地**，只在解析完成后覆盖它：
 * 新文本还没解析好时，界面继续显示上一版内容（差几十毫秒，肉眼看不出），
 * 而不是显示空白。
 */
@Composable
fun rememberMarkdownBlocks(text: String): MutableState<List<MarkdownBlock>> {
    // 这个状态**不随 text 重置** —— 它是跨版本累积的「当前最好的结果」。
    // remember 不带 key，保证重组合之间是同一个实例。
    val blocks = remember { mutableStateOf<List<MarkdownBlock>>(emptyList()) }
    LaunchedEffect(text) {
        // 空文本直接清空：新建会话、清空输入时不该留着上一条的内容。
        if (text.isBlank()) {
            blocks.value = emptyList()
            return@LaunchedEffect
        }
        blocks.value =
            withContext(Dispatchers.Default) {
                MarkdownParser.parse(text)
            }
    }
    return blocks
}

/**
 * 挂起版：在后台线程解析。
 *
 * 给不需要 Compose 状态的地方用（比如测试里直接拿块）。
 */
suspend fun parseMarkdown(text: String): List<MarkdownBlock> = withContext(Dispatchers.Default) { MarkdownParser.parse(text) }
