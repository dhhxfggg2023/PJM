package com.dhhxfggg.pjm.ui.viewmodel

/**
 * 一页「还没看过」的路径。
 *
 * [cursor] 是这一页之后的**键集游标**（files.id）：调用方下一次只取比它更新的行。
 * 空页就代表「这一页之后没有更多行」—— 调用方据此知道已经走到头。
 */
data class UnviewedPage(
    val paths: List<String>,
    val cursor: Long,
)

/**
 * 发现页的「全量打乱队列」——纯逻辑，不依赖 Android 与数据库，便于单测。
 *
 * ## 两个不同的职责，分别由两份状态负责
 *
 * | 职责 | 状态 | 生命周期 |
 * |---|---|---|
 * | 避免本次会话内重复推送同一条 | [servedThisSession] | 进程内；重建时由持久化历史播种 |
 * | 记录用户确实看过（决定一轮何时走完） | `view_history`（调用方维护） | 持久化 |
 *
 * 这两件事不能由同一个动作驱动：若「取批即写入浏览历史」，用户翻到第 1 张就退出时，
 * 这一批 10 张都会被记为看过，剩下 9 张再也不会出现。
 * 因此浏览历史只在真正上屏时由调用方写入（[DiscoveryViewModel.markViewed]）。
 *
 * ## 不变量
 *
 * 一次会话内同一个路径绝不会被产出两次：队列只放「没有浏览记录、且本次会话还没送出过」的
 * 路径，送出后即进入 [servedThisSession]。
 *
 * 会话结束（进程被杀）时 `servedThisSession` 会丢，队列由 `view_history` 重建 ——
 * 「取到了但用户没翻到」的路径会回到队列，这正是预期行为：用户没看过，不该算作已消费。
 *
 * @param unviewedPage 取一页「还没有浏览记录」的路径；入参是键集游标（files.id）
 * @param unviewedCount 分类内「还没有浏览记录」的条数（COUNT 聚合）
 * @param hasAnyPaths 指定分类内是否存在任何路径（用于区分"分类为空"与"本轮走完"）
 * @param onRoundRestart 本轮走完后的重置动作（清空该分类的浏览历史）
 *
 * ## 分类必须作为参数传入，不能读可变闭包状态
 *
 * 调用方（DiscoveryViewModel）切分类时会先改"当前模式"再作废在途批次，
 * 但已在 `takeBatch` 里挂起的旧协程仍会继续执行 `onRoundRestart` 等回调。
 * 若这些回调从闭包里读"当前分类"，旧协程就会作用到**新**分类上 ——
 * 把刚切过去的分类的浏览历史清掉（跨分类进度串味）。
 * 因此所有 DAO 回调都接收显式 `category`，由调用方在取批之初固化后一路传入。
 *
 * ## 一轮要能走得远，也要走得完（#D1）
 *
 * 「没看过的」是按页取的（一次几百条，不是整分类几万条），所以队列自己记着**分页游标**：
 * 每取完一页，游标就按 files.id 往后挪一格。这样：
 *
 * · 走得远：翻过第一页之后还能继续往后翻，不会永远卡在前 500 条；
 * · 走得完：一轮是否走完看的是 COUNT（[unviewedCount]），不是「某一页是不是空的」——
 *   没看过的超过一页时，被 LIMIT 截断的那一页永远不为空，用它判定会让大分类永远走不完一轮；
 * · 内存有界：任何时刻队列里只有一个页的量。
 */
class DiscoveryQueue(
    private val unviewedPage: suspend (String, Long) -> UnviewedPage,
    private val unviewedCount: suspend (String) -> Int,
    private val hasAnyPaths: suspend (String) -> Boolean = { _ -> true },
    private val onRoundRestart: suspend (String) -> Unit = { _ -> },
) {
    private val queue = ArrayDeque<String>()

    /**
     * 本次会话已经交出过的路径（进程内；重建时由浏览历史播种）。
     *
     * 用 10k 上限的 LRU 而不是无界 HashSet：浏览历史本身是**持久化的唯一真相**，
     * 这里只补「已交出但还没来得及写历史」的窗口；几十万条全部塞进内存没有意义。
     * 被逐出的旧路径仍在 view_history 里，下一次补队照样会被 DAO 过滤掉。
     */
    private val servedThisSession: MutableSet<String> =
        java.util.Collections.newSetFromMap(
            object : LinkedHashMap<String, Boolean>(16, 0.75f, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean = size > MAX_SERVED_PATHS
            },
        )

    /**
     * 本轮里「不可用」的路径（磁盘上已删 / 时长无效 / 0 字节）。
     *
     * 这些路径被 [nextBatch] 记为 served 却永远不会写浏览历史，
     * 不排除掉就会一轮轮被重新抽出来、重新过滤（#154）。
     * 由调用方（DiscoveryViewModel）在判定文件不可用时登记。
     */
    private val unusablePaths = HashSet<String>()

    /**
     * 每个分类的分页游标（files.id）：这一分类已经取到哪儿了。
     *
     * 必须按分类各记一份：分类之间互不相干，切分类不能把上一类的进度带过去。
     * 重开一轮（[restartNextRound]）与切换分类（[dropPending]）时归零。
     */
    private val cursorByCategory = HashMap<String, Long>()

    /**
     * 本轮已经补过一次「快速划过的内容」的分类。
     *
     * 每轮只补一次机会：补完用户还是没看，再补就是同一批内容反复重播。
     */
    private val releasedCategories = HashSet<String>()

    /** 登记一批「本轮不可用」的路径（调用方在过滤掉坏文件时调用） */
    fun markUnusable(paths: Collection<String>) {
        if (paths.isEmpty()) return
        unusablePaths.addAll(paths)
    }

    /** 清空「本轮不可用」名单（切分类时调用） */
    fun clearUnusable() {
        unusablePaths.clear()
    }

    /**
     * 上一批最后交出的一条；重开一轮时用来避免轮次交界处立刻重播同一条。
     */
    private var lastServedPath: String? = null

    /**
     * 当前待消费队列长度，供诊断与测试使用。
     */
    val pendingCount: Int get() = queue.size

    /**
     * 重开一轮的次数；调用方可据此区分同一会话内与跨轮。
     */
    var roundRestarts: Int = 0
        private set

    private companion object {
        /** 本次会话去重集合上限；持久化浏览历史才是完整记录 */
        const val MAX_SERVED_PATHS = 10_000
    }

    /**
     * 用持久化历史播种「本次会话交出过什么」，由调用方在 ViewModel 构造时调用一次。
     */
    fun seedServed(paths: Collection<String>) {
        servedThisSession.addAll(paths)
    }

    /**
     * 标记某条已被用户看过，由调用方在真正上屏时调用，用于本会话去重。
     */
    fun markServed(path: String) {
        if (path.isNotBlank()) servedThisSession.add(path)
    }

    /**
     * 取下一批路径；不足 [limit] 条时返回剩余的（可能少于 [limit]，这正是"一轮的尾巴"）。
     *
     * 只在整个队列被取空时才补队，绝不在队列还有存量时往里追加：
     * 那样会把两批洗牌结果混在一起，调用方再也判断不出本轮是否走完。
     *
     * 也不在这里自动重开一轮：重开会让本次调用跨越轮次边界，
     * 调用方（以及它的测试）就再也无法把某一批归属到确定的轮次。
     * 重开由调用方在拿到空批次后调用 [restartNextRound] 显式完成。
     *
     * @param category 本次取批所属分类，一路传给 DAO 回调；见类注释「分类必须作为参数传入」。
     */
    suspend fun nextBatch(
        limit: Int,
        category: String,
    ): List<String> {
        if (limit <= 0) return emptyList()
        while (queue.isEmpty()) {
            if (!pump(category)) break
        }
        val batch = ArrayList<String>(minOf(limit, queue.size))
        while (batch.size < limit) {
            val next = queue.removeFirstOrNull() ?: break
            servedThisSession.add(next)
            batch.add(next)
        }
        if (batch.isNotEmpty()) lastServedPath = batch.last()
        return batch
    }

    /**
     * 补队一次：纳入「还没有浏览记录、本次会话没送出过、也不在队列里」的路径。
     *
     * 一次只取一页（[unviewedPage]），并把分页游标推进到这一页之后：
     * 没看过的行超过一页时，游标必须跟着走，否则永远只翻得到第一页（#D1）。
     *
     * 整页都被过滤掉（本次会话都送出了 / 本轮不可用）时继续翻下一页 ——
     * 翻到空页才算走到头（空页 = 这一页之后没有更多行）。
     *
     * @param category 本次补队所属分类（由调用方固化传入）。
     * @return 队列是否获得新内容
     */
    private suspend fun pump(category: String): Boolean {
        while (true) {
            val cursor = cursorByCategory[category] ?: 0L
            val page = unviewedPage(category, cursor)
            if (page.paths.isEmpty()) return false
            // 游标先推进：整页都被过滤掉时也要往前走，否则会在同一页上原地打转
            if (page.cursor <= cursor) return false
            cursorByCategory[category] = page.cursor
            val pending = queue.toHashSet()
            val candidates =
                page.paths.filter {
                    it.isNotBlank() && it !in servedThisSession && it !in pending && it !in unusablePaths
                }
            if (candidates.isEmpty()) continue
            queue.addAll(candidates.shuffled())
            return true
        }
    }

    /**
     * 预排一批路径到队头（「没看过的优先」顺序偏好）。
     *
     * 只在队列为空时生效，理由同 [nextBatch]。
     *
     * @return 实际排入的条数
     */
    fun seed(paths: List<String>): Int {
        if (queue.isNotEmpty()) return 0
        val visible = paths.filter { it.isNotBlank() && it !in servedThisSession }.distinct()
        if (visible.isEmpty()) return 0
        queue.addAll(visible)
        return visible.size
    }

    /**
     * 本轮是否已经走完（分类内有内容，且已无"没看过"的路径）。
     *
     * 只看浏览历史：一轮的边界是用户把库看完一遍，与本次会话送出过什么无关。
     * 分类为空时返回 false —— 空库不等于看完，否则调用方会不断重开一轮、空转。
     *
     * 判定看的是**计数**而不是某一页：没看过的行超过一页时，
     * 被 LIMIT 截断的那一页永远不为空，用它判定会让大分类永远走不完一轮（#D1）。
     */
    suspend fun isRoundComplete(category: String): Boolean = hasAnyPaths(category) && unviewedCount(category) == 0

    /**
     * 只清空待消费队列（切换分类时用）。
     *
     * 与 [restartNextRound] 的区别：后者是「本轮走完、重开一轮」，会连浏览历史一起清；
     * 切分类只是换了内容来源，看过什么仍然有效，清掉会让用户切回来时重播。
     *
     * 顺带把分页游标归零：被丢弃的待消费内容还在数据库里，
     * 游标不归零就再也取不到它们（切回这个分类时那部分内容会凭空消失）。
     */
    fun dropPending() {
        queue.clear()
        cursorByCategory.clear()
    }

    /**
     * 补一次「快速划过的内容」：把「本次会话送出过、但数据库里仍记为没看过」的路径放掉，
     * 让它们能重新入队。
     *
     * 为什么要放：这些页被送出却没写浏览历史（用户划得太快），
     * 它们会让「没看过的条数」一直降不下来 —— 本轮永远收不了尾，发现页再也刷不出新内容。
     *
     * 为什么只放这一部分：
     * · 「用户确实看过」的路径不在放行名单里（view_history 已经把它们挡在查询之外），
     *   整批放行会把用户刚看过的内容复活成重复推送；
     * · 「本次会话没送出过」的路径本来就没被占位，不需要放。
     *
     * 放行范围只覆盖「已经消费过的那几页」：页扫描只走到当前分页游标为止，
     * 耗时随已消费量走，不随库大小走（几万条的大分类也不会被整库重扫）。
     *
     * 放行后**不直接把它们塞回队列**，而是把分页游标退回起点，让补队一页一页重新取：
     * 这样队列里始终只有一个页的量（几百条），而不是把几万条一次性堆进内存（#17、#D1）。
     *
     * 每轮只补一次机会：补完用户还是没看，再补就是同一批内容反复重播（#D1）。
     *
     * @param category 要补看的分类（由调用方固化传入）
     * @return 实际放行的条数；0 表示本轮已经补过，或没有可补的内容
     */
    suspend fun releaseUnviewed(category: String): Int {
        if (category in releasedCategories) return 0
        val consumedUntil = cursorByCategory[category] ?: 0L
        var cursor = 0L
        var released = 0
        while (cursor < consumedUntil) {
            val page = unviewedPage(category, cursor)
            if (page.paths.isEmpty()) break
            if (page.cursor <= cursor) break
            cursor = page.cursor
            // 这一页是数据库里「还没看过」的：其中本次会话送出过的那些就是被快速划走、
            // 没真正看过的（本轮已判为不可用的坏文件不放行：放行也播不了，还会被反复过滤）
            val recoverable = page.paths.filter { it in servedThisSession && it !in unusablePaths }
            if (recoverable.isEmpty()) continue
            recoverable.forEach { servedThisSession.remove(it) }
            released += recoverable.size
        }
        if (released == 0) return 0
        releasedCategories += category
        // 游标退回起点：被放行的路径 id 在当前游标之前，靠游标已经取不回来了。
        // 退回之后由补队重新一页一页取回来（每页几百条，内存仍然有界）。
        cursorByCategory[category] = 0L
        return released
    }

    /**
     * 只放开指定路径的「已送出」占位。
     *
     * 用于「这一批全部是坏文件」的情形：它们被 [nextBatch] 记为 served，
     * 却永远不会写进浏览历史（用户根本没看到）。不放掉占位的话，
     * 本轮永远等不到它们被「看过」，队列一空就整轮重拉 ——
     * 用户看到的是「发现页刷不出东西」，后台是无限次全表查询（#154）。
     *
     * 只放开这一批，不动其它路径的占位，避免同一轮里已经真正看过的内容被重播。
     *
     * @param paths 要放开占位的路径
     */
    fun forgetServed(paths: List<String>) {
        if (paths.isEmpty()) return
        servedThisSession.removeAll(paths.toSet())
    }

    /**
     * 开新一轮：清空该分类的浏览历史，并把全库重新洗牌。
     *
     * 只应在 [isRoundComplete] 为 true 时调用，否则会把本轮还没送出的路径一起重排，
     * 等于变相允许重复。
     * 另一处合法调用：补看机会用完、这一轮到此为止时（见 [releaseUnviewed]）。
     *
     * @param category 本轮所属分类（由调用方固化传入，重开只能清这个分类的历史）。
     * @return 是否成功排入内容（分类为空时为 false）
     */
    suspend fun restartNextRound(category: String): Boolean {
        queue.clear()
        servedThisSession.clear()
        // 新一轮从头走：游标归零（本分类的浏览历史刚被清空，整分类重新入队）
        cursorByCategory[category] = 0L
        releasedCategories -= category
        onRoundRestart(category)
        roundRestarts++
        val ok = pump(category)
        // 新一轮的第一条如果正好是上一轮最后一条，往队尾挪一下，避免交界处立刻重播
        if (ok && queue.size > 1 && queue.first() == lastServedPath) {
            queue.addLast(queue.removeFirst())
        }
        return ok
    }
}
