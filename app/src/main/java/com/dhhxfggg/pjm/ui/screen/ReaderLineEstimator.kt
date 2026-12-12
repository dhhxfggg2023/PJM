package com.dhhxfggg.pjm.ui.screen

import android.text.Layout
import android.text.Spannable
import android.text.SpannableString
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.LeadingMarginSpan
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil

/**
 * 阅读器段落行数估算器。
 *
 * 不逐段构建 StaticLayout：十万段就是十万次完整断行测量加大量临时对象，
 * 首次打开会卡几秒。这里用「按字符宽度估算 + 少量精确测量兜底」：
 *  - 纯全角 CJK（汉字/全角标点）等宽，行数 = ceil(字数 / 每行字数)，与
 *    StaticLayout 的贪心断行一致，连 breakText 都不用调；
 *  - 含半角/空白的段落用 [TextPaint.breakText] 逐行推进，仍是 O(字数) 的轻量扫描；
 *  - 只有估算恰好把禁则标点甩到行首/行尾时才做一次精确 StaticLayout，
 *    这类段落占比很小，既保证分页不系统性偏移，又保住打开速度。
 *
 * 精确测量与最终渲染共用同一套参数：FontFamily.Serif → Typeface.SERIF（由调用方设置的
 * TextPaint 带进来），includeFontPadding=false → setIncludePad(false)，
 * 行距倍数不影响断行位置，由调用方在算高度时单独乘。
 */
internal class ReaderLineEstimator(
    private val paint: TextPaint,
    private val widthPx: Int,
    private val cache: ReaderLineCache,
    private val cacheKey: String,
    /**
     * 首行缩进的像素宽度；0 = 无缩进。
     *
     * ### 为什么缩进要单独算
     *
     * Android 的排版对首行缩进是**减宽**，不是「右移起点」：
     * `StaticLayout` 里 `firstWidth -= sp[i].getLeadingMargin(true)`，
     * 第一行的可用宽度因此**少了缩进那么多**。
     *
     * 后果：段落第一行可能因此多占一行。
     * 若测量时不算缩进，分页会算得偏乐观 —— 每页底部溢出一点，
     * 最后一段被顶到可视区外，页码与实际内容也对不上。
     *
     * 所以这里对首行用更窄的宽度单独量一次。
     */
    private val firstLineIndentPx: Int = 0,
) {
    // 全角字符宽度就是一个字号；用它算每行能塞多少字
    private val fullWidthPx = paint.measureText(UNIFORM_SAMPLE).coerceAtLeast(1f)
    private val charsPerLine = (widthPx / fullWidthPx).toInt().coerceAtLeast(1)

    /** 首行的每行字数（扣掉缩进）；缩进后放不下一个字时退化为 1 */
    private val firstLineCharsPerLine =
        ((widthPx - firstLineIndentPx) / fullWidthPx).toInt().coerceAtLeast(1)

    /** 首行宽度（像素）；无缩进时等于整行宽度 */
    private val firstLineWidthPx = (widthPx - firstLineIndentPx).coerceAtLeast(1)

    /** 估算一段占几行；空串返回 0，由调用方按空段规则算高度 */
    fun measure(text: String): Int {
        if (text.isEmpty()) return 0

        if (isUniformCjk(text)) {
            // 禁则检查放在缓存查询之前：同样长度的段落标点位置不同，结果可能不同，
            // 所以只缓存「确认安全」的纯等宽估算，危险段落每次都精确测量。
            if (hasBreakRisk(text, charsPerLine)) return exact(text)
            cache.uniformLineCount(cacheKey, text.length)?.let { return it }
            val lines = uniformLineCount(text.length)
            cache.storeUniformLineCount(cacheKey, text.length, lines)
            return lines
        }

        // 半角/空白/emoji 等混合文本：breakText 按字符贪心填充，和 SIMPLE 断行策略同构
        var lines = 0
        var pos = 0
        var risky = false
        // 首行用更窄的宽度（扣掉缩进）
        val firstWidth = firstLineWidthPx.toFloat()
        while (pos < text.length) {
            val limit = if (lines == 0) firstWidth else widthPx.toFloat()
            val consumed = paint.breakText(text, pos, text.length, true, limit, null)
            // 单字符宽度必然小于行宽（charsPerLine >= 1），防御性退出避免死循环
            if (consumed <= 0) break
            pos += consumed
            lines++
            if (pos < text.length && isBreakRiskyAt(text, pos)) risky = true
        }
        if (risky) return exact(text)
        return lines.coerceAtLeast(1)
    }

    /**
     * 等宽 CJK 段落的行数：首行按扣掉缩进的宽度算，其余按整行宽度算。
     *
     * 拆成两段算而不是整体除 —— 缩进只影响第一行，
     * 把它摊到整段上会算少一行（首行放不满，整段要挪一个字符下来）。
     */
    private fun uniformLineCount(length: Int): Int {
        if (firstLineIndentPx <= 0) {
            return ceil(length.toFloat() / charsPerLine).toInt().coerceAtLeast(1)
        }
        if (length <= firstLineCharsPerLine) return 1
        val rest = length - firstLineCharsPerLine
        val restLines = ceil(rest.toFloat() / charsPerLine).toInt()
        return (1 + restLines).coerceAtLeast(1)
    }

    private fun hasBreakRisk(
        text: String,
        step: Int,
    ): Boolean {
        var boundary = step
        while (boundary < text.length) {
            if (isBreakRiskyAt(text, boundary)) return true
            boundary += step
        }
        return false
    }

    private fun isBreakRiskyAt(
        text: String,
        boundary: Int,
    ): Boolean {
        if (boundary <= 0 || boundary >= text.length) return false
        // 行首不允许出现闭标点，行尾不允许出现开标点；命中时 Minikin 会挪断点，
        // 纯宽度公式 / breakText 都模拟不了这一步，只能交回 StaticLayout。
        return text[boundary] in NO_LINE_START || text[boundary - 1] in NO_LINE_END
    }

    /**
     * 与渲染一致的精确测量：只在少数风险段落上调用。
     *
     * ### 缩进怎么交给 StaticLayout
     *
     * 用 [android.text.style.LeadingMarginSpan]：这正是 Compose 的 `TextIndent`
     * 在 Android 上的底层实现（`SpannableExtensions.android.kt`），
     * 而 `StaticLayout` 对它的处理正是 `firstWidth -= getLeadingMargin(true)` ——
     * 与真实渲染**完全同一条路径**。
     *
     * 这样量出来的行数与渲染出来的行数必然一致，
     * 不需要自己在外面近似「首行少几个字」。
     */
    private fun exact(text: String): Int = layout(text).lineCount

    @Suppress("WrongConstant") // BREAK_STRATEGY_SIMPLE = 0；LineBreaker 常量要 API 29，minSdk 24 用不了
    private fun layout(
        text: String,
        indentPx: Int = firstLineIndentPx,
    ): StaticLayout {
        val source: CharSequence =
            if (indentPx > 0) {
                SpannableString(text).apply {
                    setSpan(
                        LeadingMarginSpan.Standard(indentPx, 0),
                        0,
                        text.length,
                        Spannable.SPAN_EXCLUSIVE_EXCLUSIVE,
                    )
                }
            } else {
                text
            }
        return StaticLayout.Builder
            .obtain(source, 0, text.length, paint, widthPx)
            .setIncludePad(false)
            .setLineSpacing(0f, 1f)
            .setBreakStrategy(SIMPLE_BREAK_STRATEGY)
            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
            .build()
    }

    /** 切分后的超长段片断：同时携带 StaticLayout 算出的精确行数，避免外部再拿字符数猜行数 */
    internal data class SplitChunk(
        val text: String,
        val lineCount: Int,
    )

    /**
     * 把一段超长文本按真实断行位置切成每段不超过 [maxLines] 行的若干段。
     *
     * 左右翻页模式不允许页内滚动，所以比一页还高的段落必须在排版阶段切开，
     * 否则内容会被 pager 裁掉且永远翻不到。
     *
     * ### 为什么切点优先落在句末
     * 只按行边界切，切点落在一句话的中间：前一页停在「…可每次写到一半就停」，
     * 下半句翻到下一页 —— 读起来就是「句子只显示了一半」。
     * 所以每一刀都尽量落在句末标点之后，让上一页以完整的句子收尾。
     *
     * 两个例外仍按行边界切：
     * - 窗口里找不到句末标点（整段就是一句话）；
     * - 找到的句末太靠前（不足窗口一半），按它切会让这一页空掉大半，比断句更难看。
     *
     * ### 为什么每切一刀都重新排版
     * 切出来的片段单独排版后行数可能与它在原段里的行数不同（首行缩进只给第一片）。
     * 这里拿切片自己排一遍，行数就是渲染时的行数，页面不会因为切分而溢出。
     */
    fun splitToFit(
        text: String,
        maxLines: Int,
    ): List<String> = splitToFitWithLines(text, maxLines).map { it.text }

    fun splitToFitWithLines(
        text: String,
        maxLines: Int,
    ): List<SplitChunk> {
        if (text.isEmpty() || maxLines <= 0) return listOf(SplitChunk(text, if (text.isEmpty()) 0 else 1))
        val out = ArrayList<SplitChunk>()
        var rest = text
        var first = true
        while (true) {
            // 第一片保持段落的首行缩进，续排片不缩进（与渲染时的样式一致）
            val layout = layout(rest, if (first) firstLineIndentPx else 0)
            if (layout.lineCount <= maxLines) {
                out.add(SplitChunk(rest, layout.lineCount))
                break
            }
            val windowEnd = layout.getLineEnd(maxLines - 1)
            val sentenceCut = sentenceCutOffset(rest, 0, windowEnd)
            val rawCut =
                if (sentenceCut > 0 && sentenceCut >= windowEnd / 2) {
                    sentenceCut
                } else {
                    windowEnd
                }
            var cut = rawCut.coerceIn(1, rest.length)
            // 句末切点后面紧跟的换行要留在这一片里：分给下一片会让它以空行开头，行数就多算一行
            while (cut < rest.length && rest[cut] == '\n') cut++
            out.add(SplitChunk(rest.substring(0, cut), layout.getLineForOffset(cut - 1) + 1))
            rest = rest.substring(cut)
            first = false
        }
        return out
    }

    companion object {
        private const val UNIFORM_SAMPLE = "汉"

        /**
         * Layout.BREAK_STRATEGY_SIMPLE 的值就是 0；LineBreaker.BREAK_STRATEGY_SIMPLE
         * 是 API 29 才有的类，minSdk 24 引用不了，所以这里沿用常量值。
         */
        @Suppress("WrongConstant")
        private const val SIMPLE_BREAK_STRATEGY = Layout.BREAK_STRATEGY_SIMPLE

        // 闭标点不能出现在行首，开标点不能出现在行尾
        private const val NO_LINE_START = "、。，．・：；？！）〕］｝〉》」』】〗〙〟’”％＠,.:;?!)]}>"
        private const val NO_LINE_END = "（［｛〈《「『【〔〖“‘([{<"

        private fun isUniformCjk(text: String): Boolean {
            for (ch in text) {
                val c = ch.code
                // 浊点/半浊点是零宽组合符，混进来就不再等宽
                if (c == 0x3099 || c == 0x309A || c == 0x309B || c == 0x309C) return false
                if (c in 0x3400..0x4DBF || c in 0x4E00..0x9FFF) continue // CJK 汉字
                if (c in 0x3000..0x303F) continue // CJK 标点与符号（全角）
                if (c in 0xFF01..0xFF60) continue // 全角 ASCII 变体
                return false
            }
            return true
        }
    }
}

/**
 * 在 `[from, limit)` 里找**最后一个完整句子的结束位置**（返回值就是切点下标）。
 *
 * ### 为什么需要它
 * 超长段落跨页时必须切开，只按行边界切会把一句话劈成两半：
 * 上一页停在「…可每次写到一半就停」，下半句翻到下一页 —— 用户看到的是「句子只显示了一半」。
 * 切点挪到句末标点之后，每一页都停在完整的句子边界上。
 *
 * ### 收尾符号要跟着上一页走
 * 「他说：『走吧。』」里的 `』` 属于这一句，不能留到下一页当行首，
 * 所以切点会越过紧随其后的引号、括号，但不会越过 [limit]（那是本页最后一行的行尾）。
 *
 * @param text 待切分的整段文本
 * @param from 起点（含）
 * @param limit 上限（不含），一般取最后一行的行尾
 * @return 切点下标；找不到句末标点时返回 -1
 */
internal fun sentenceCutOffset(
    text: String,
    from: Int,
    limit: Int,
): Int {
    val safeFrom = from.coerceIn(0, text.length)
    val safeLimit = limit.coerceIn(safeFrom, text.length)
    for (i in safeLimit - 1 downTo safeFrom) {
        if (text[i] in SENTENCE_ENDS) {
            var cut = i + 1
            while (cut < safeLimit && text[cut] in SENTENCE_TAILS) cut++
            return cut
        }
    }
    return -1
}

/** 句末标点：到这里就算一句话说完了 */
private const val SENTENCE_ENDS = "。！？…!?；;"

/** 紧跟在句末标点后、仍属于这一句的收尾符号 */
private const val SENTENCE_TAILS = "」』”’）】》〉〕］｝\"')]}"

/**
 * 行数缓存。key 由「字号 px + 行宽 px」组成：
 * 行距、主题、书签这些变化都不改行数，可以直接复用；字号或页宽变了才换桶重算。
 *
 * 并发读写：测量在 Dispatchers.Default 上按核数切片并行，所以用 ConcurrentHashMap。
 */
internal class ReaderLineCache {
    private val byKey = ConcurrentHashMap<String, IntArray>()
    private val byLength = ConcurrentHashMap<String, ConcurrentHashMap<Int, Int>>()

    /** 整本的行数结果；行距变化走这条分支，一次断行都不用做 */
    fun lines(
        key: String,
        size: Int,
    ): IntArray? = byKey[key]?.takeIf { it.size == size }

    fun store(
        key: String,
        lines: IntArray,
    ) {
        byKey[key] = lines
    }

    /** 同一排版桶内，等宽 CJK 段落按长度共享行数 */
    fun uniformLineCount(
        key: String,
        length: Int,
    ): Int? = byLength[key]?.get(length)

    fun storeUniformLineCount(
        key: String,
        length: Int,
        lines: Int,
    ) {
        byLength.computeIfAbsent(key) { ConcurrentHashMap() }[length] = lines
    }
}
