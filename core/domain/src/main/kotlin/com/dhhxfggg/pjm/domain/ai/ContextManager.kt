package com.dhhxfggg.pjm.domain.ai

/**
 * 上下文管理：决定「这一轮请求里带哪些历史」。
 *
 * ### 为什么需要它
 * 上下文是**有限注意力预算**（Anthropic 的 context engineering 原文）：
 * 每加一个 token 都在消耗，而长对话真正需要保留的往往只有最近几轮。
 * 但直接截断又会丢掉关键信息（「我刚才说的那个文件叫什么来着」）。
 *
 * 这里用三件事解决：
 *  1. **保底最近 N 轮** —— 最近的对话最常被引用；
 *  2. **压缩更早的部分** —— 老的轮次压成一句摘要，保留「聊过什么」；
 *  3. **工具输出限量** —— 见 [ToolOutputLimit]。
 *
 * ### 摘要从哪来
 * 摘要**不额外调用一次模型**：那要钱、要时间、还要网络。
 * 这里用**本地摘要**：把老轮次压成「角色 + 首句」的形式。
 * 它不漂亮，但足够回答「我们之前聊过什么」，
 * 且**不引入新的外部依赖**（这个应用是本地优先的）。
 *
 * 若将来要真正的模型摘要，替换点只有 [compress] 一处。
 */
object ContextManager {
    /** 保底带进请求的最近轮数 */
    const val KEEP_RECENT_TURNS = 12

    /** 单条消息进入请求时的字符上限 */
    const val MAX_MESSAGE_CHARS = 8000

    /** 压缩摘要里，每条历史最多取多少字符 */
    private const val SUMMARY_HEAD_CHARS = 60

    /**
     * 摘要整体的字符上限。
     *
     * ### 为什么必须封顶
     * 摘要是**逐条列举**的：老会话有 200 轮就有 200 行，一行约 70 字 ——
     * 一万四千字塞进每轮请求。那不是「压缩」，而是把丢不掉的历史换个形式继续膨胀，
     * 而且越聊越贵：用户在长会话里只看到费用线性上涨，找不到原因。
     *
     * 1200 字约等于 1200 token，对「知道我先前聊过什么」够用了。
     * 超出时保留**离当前最近的那一段**（与正在继续的话题最相关），
     * 更早的折成一行「更早的 N 条已省略」——
     * 明确说省了，比悄悄截断诚实：模型知道自己看到的是节选。
     */
    private const val MAX_SUMMARY_CHARS = 1_200

    /** 摘要最多列多少条（与字符上限一起生效，先到先算） */
    private const val MAX_SUMMARY_LINES = 24

    private val SHARED_WHITESPACE_RUN = Regex("\\s+")

    /**
     * 一次上下文装配的结果。
     *
     * @property items 真正要发出去的历史（按时间顺序）
     * @property summary 压缩出来的摘要，没有可压缩内容时为 null
     */
    data class Packed<T>(
        val items: List<T>,
        val summary: String?,
        /** 因为**超出 token 预算**而被额外丢掉的轮数（不含本来就已被摘要的旧轮） */
        val droppedByBudget: Int = 0,
    )

    /**
     * 一条要进摘要的旧消息。
     *
     * @property speaker 谁说的（「用户」/「助手」）。**由角色显式给出**，不靠推断：
     *   按正文内容猜说话人在用户重复同一句话时会判错，
     *   而摘要是回喂给模型的，判错等于让它以为某个问题是自己问的。
     * @property text 正文
     */
    data class SummaryLine(
        val speaker: String,
        val text: String,
    )

    /**
     * 把消息序列切成**轮次**。
     *
     * 一轮 = 一个用户输入 + 其后所有的助手/工具消息，直到下一个用户输入为止。
     *
     * ### 为什么按轮次而不是按条数
     * 40 条消息可能只是 5 轮（工具结果多），也可能等于 20 轮（纯问答）——
     * 同一个数字，实际携带的信息量差 4 倍。
     * 而且按条数截断会留下**孤儿工具结果**（没有对应助手 tool_calls 的 tool 消息），
     * 那种消息会让部分 API 直接 400。按轮次整轮丢弃天然避免了这个。
     *
     * @param isNewRound 判断这一项是否开启新一轮（用户消息为真）
     */
    fun <T> splitIntoRounds(
        items: List<T>,
        isNewRound: (T) -> Boolean,
    ): List<List<T>> {
        val rounds = mutableListOf<List<T>>()
        var current = mutableListOf<T>()
        for (item in items) {
            if (isNewRound(item) && current.isNotEmpty()) {
                rounds.add(current)
                current = mutableListOf()
            }
            current.add(item)
        }
        if (current.isNotEmpty()) rounds.add(current)
        return rounds
    }

    /**
     * 装配上下文。
     *
     * @param items 全部历史，按时间顺序
     * @param isNewRound 判断这一项是否开启新一轮
     * @param keepRecent 保底保留的最近轮数
     * @param summarize 把一条旧消息转成摘要行；**返回 null 表示这一条不进摘要**。
     *   工具输出必须返回 null —— 见 [compress] 的说明。
     * @param maxTokens token 预算；0 = 不按 token 裁（只按轮数）。
     *   服务端声明了上下文窗口时由调用方换算后传入。
     * @param sizeOf 单条消息的 token 估算。`maxTokens > 0` 时必须给出，
     *   否则预算永远算作 0、整个参数形同虚设。
     */
    fun <T> pack(
        items: List<T>,
        isNewRound: (T) -> Boolean,
        summarize: (T) -> SummaryLine?,
        keepRecent: Int = KEEP_RECENT_TURNS,
        maxTokens: Int = 0,
        sizeOf: (T) -> Int = { 0 },
    ): Packed<T> {
        val rounds = splitIntoRounds(items, isNewRound)
        // 既没有要压缩的旧轮、也没有预算压力：原样返回
        if (rounds.size <= keepRecent && maxTokens <= 0) {
            return Packed(items = items, summary = null)
        }

        val roundTokens = IntArray(rounds.size) { index -> rounds[index].sumOf(sizeOf) }
        val keptTokens = IntArray(rounds.size + 1)
        for (i in rounds.indices.reversed()) {
            keptTokens[i] = keptTokens[i + 1] + roundTokens[i]
        }

        // 摘要只保留离当前最近的有限行。预算裁剪时 start 只会递增，
        // 因此逐轮加入并同步淘汰最旧行即可，不必每次重新遍历整个前缀。
        val summaryWindow = ArrayDeque<String>()
        var summaryWindowChars = 0
        var summaryTotalLines = 0
        var summaryStart = 0

        fun addSummaryLine(line: SummaryLine) {
            val entry = renderSummaryLine(line) ?: return
            summaryTotalLines++
            summaryWindow.addLast(entry)
            summaryWindowChars += entry.length + 1
            while (summaryWindow.size > MAX_SUMMARY_LINES ||
                summaryWindowChars > MAX_SUMMARY_CHARS
            ) {
                val removed = summaryWindow.removeFirst()
                summaryWindowChars -= removed.length + 1
            }
        }

        fun summaryOf(start: Int): String? {
            while (summaryStart < start) {
                rounds[summaryStart].forEach { item ->
                    summarize(item)?.let(::addSummaryLine)
                }
                summaryStart++
            }
            if (summaryTotalLines == 0) return null
            return summaryHeader(summaryTotalLines - summaryWindow.size) + "\n" + summaryWindow.joinToString("\n")
        }

        fun tokensOf(start: Int): Int {
            val summary = summaryOf(start)
            return keptTokens[start] + estimateTokens(summary.orEmpty())
        }

        // 按轮次切：最后 keepRecent 轮全留，更早的压成摘要。
        // 按**条数**回退到 keepRecent 是不行的 —— 一轮可能有多条。
        var start = (rounds.size - keepRecent).coerceAtLeast(0)
        var dropped = 0
        // 仍然超预算时，继续从**最旧端整轮**丢。
        //
        // ### 为什么按轮丢，而不是按条
        // 拆开一轮会留下两种残骸：没有提问的回答，或者没有 assistant tool_calls 的
        // 孤儿 tool 消息 —— 后者会让部分 API 直接 400。**最后一轮永不丢**：
        // 那是用户刚问的这一句，丢了这次请求就没意义了。
        while (maxTokens > 0 && rounds.size - start > 1 && tokensOf(start) > maxTokens) {
            start++
            dropped++
        }
        if (start == 0) return Packed(items = items, summary = null)
        val summary = summaryOf(start)
        return Packed(
            items = rounds.subList(start, rounds.size).flatten(),
            summary = summary,
            droppedByBudget = dropped,
        )
    }

    /**
     * 粗估一段文本的 token 数。
     *
     * ### 为什么不用 tiktoken
     * 那要带一份几百 KB 的词表，而这里只需要一个**保守的上界**：
     * 估多了只会在窗口边沿少带一轮，估少了会直接 400。所以采用偏保守的经验式。
     *
     * - CJK 与全角标点按 **1 字 1 token**（实际多数分词器在 0.7–1.2 之间）；
     * - 其余按 **4 字 1 token**（英文与代码的常见比例）。
     */
    fun estimateTokens(text: String): Int {
        if (text.isEmpty()) return 0
        var wide = 0
        for (c in text) if (c.code >= 0x2E80) wide++
        val narrow = text.length - wide
        return wide + (narrow + 3) / 4
    }

    /**
     * 把一批旧消息压成一句摘要。
     *
     * 格式刻意做成**逐条列举**而不是一段话：
     * 模型看「用户问过 X、模型答过 Y」比看一段概括更容易接上话。
     *
     * ### 说话人必须由调用方给出
     * 摘要会作为 **user 角色**的消息回喂给模型。里面若把助手的话标成用户说的，
     * 模型会把上一轮自己的结论当成用户的要求，顺着往下「再确认一遍」。
     * 按正文内容猜说话人在用户重复同一句话时必然判错，所以这里不接受裸文本。
     *
     * ### 工具输出不进摘要
     * 摘要整体是一条 user 消息，工具输出混进去就等于把它降级成「用户说的话」——
     * 那正是注入防护要堵的口子。调用方对工具行返回 null 把它们挡在外面。
     *
     * @param lines 每条要进摘要的消息（已含说话人）
     */
    fun compress(lines: List<SummaryLine>): String? {
        if (lines.isEmpty()) return null
        val rendered = lines.mapNotNull(::renderSummaryLine)
        if (rendered.isEmpty()) return null

        // 从**最后一条**往前取：摘要是给「接着聊」用的，离当前越近越有用。
        // 条数与字符数两个上限谁先到算谁。
        val kept = ArrayDeque<String>()
        var used = 0
        for (i in rendered.indices.reversed()) {
            val entry = rendered[i]
            if (kept.size >= MAX_SUMMARY_LINES) break
            val cost = entry.length + 1
            if (used + cost > MAX_SUMMARY_CHARS) break
            kept.addFirst(entry)
            used += cost
        }
        return summaryHeader(rendered.size - kept.size) + "\n" + kept.joinToString("\n")
    }

    private fun renderSummaryLine(line: SummaryLine): String? {
        val first =
            line.text
                .replace(SHARED_WHITESPACE_RUN, " ")
                .trim()
                .take(SUMMARY_HEAD_CHARS)
                .takeIf { it.isNotEmpty() }
                ?: return null
        return "- ${line.speaker}：$first" + if (first.length >= SUMMARY_HEAD_CHARS) "…" else ""
    }

    private fun summaryHeader(omitted: Int): String =
        if (omitted > 0) {
            "（以下是较早对话的摘要；更早的 $omitted 条已省略）"
        } else {
            "（以下是较早对话的摘要）"
        }

    /**
     * 裁剪单条消息的长度。
     *
     * 超长消息（粘贴了一大段日志之类）不能让单条就吃掉整个预算。
     */
    fun clip(text: String): String =
        if (text.length <= MAX_MESSAGE_CHARS) {
            text
        } else {
            text.take(MAX_MESSAGE_CHARS) + ToolOutputLimit.TRUNCATION_NOTICE
        }
}
