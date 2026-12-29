package com.dhhxfggg.pjm.domain.transfer

data class TransferPushPlanResult(
    val processedCount: Int,
    val pushedCount: Int,
    val skippedCount: Int,
    val alreadyOnPc: Int,
    val failedCount: Int,
    val bytes: Long,
    val avgSpeed: Long,
    val fatalCount: Int,
    val fatalError: String?,
    val cancelled: Boolean,
    val failedItems: List<PushFailure>,
)

/**
 * 大规模推送的分批流式执行器（纯逻辑）：
 * 每页最多取 [pageSize]（默认 1000）条做电脑已传预筛，再把待传项交给 [TransferPushRunner] 执行。
 * 进度口径严格单调：done = 已完成页累计 + 本页预筛跳过数 + 本页已发送处理数，绝不把未发送项提前算进 done。
 */
object TransferPushPlanRunner {
    suspend fun run(
        pageSize: Int = 1000,
        isCancelled: () -> Boolean,
        loadPage: suspend (afterId: Long, limit: Int) -> List<PushJobItem>,
        filterAlreadyPushed: suspend (batch: List<PushJobItem>) -> Set<String>,
        transferOne: suspend (item: PushJobItem, index: Int, total: Int, onSent: (Long) -> Unit) -> Boolean,
        onProgress: (done: Int, total: Int, bytes: Long, skipped: Int, failed: Int, speed: Long, avgSpeed: Long, error: String?) -> Unit,
    ): TransferPushPlanResult {
        val size = pageSize.coerceIn(1, 2000)
        var afterId = 0L
        var completedPagesDone = 0
        var pushedTotal = 0
        var pcSkippedTotal = 0
        var alreadyOnPc = 0
        var bytesTotal = 0L
        var fatalError: String? = null
        var fatalCount = 0
        val failedAll = ArrayList<PushFailure>()
        val startMs = System.currentTimeMillis()

        while (!isCancelled() && fatalError == null) {
            val page = loadPage(afterId, size)
            if (page.isEmpty()) break
            val nextId = page.last().entity.id
            if (nextId <= afterId) break
            afterId = nextId
            val preExistingIds = filterAlreadyPushed(page)
            val present = page.filter { it.uuid !in preExistingIds }
            val skippedThisPage = page.size - present.size
            alreadyOnPc += skippedThisPage
            val pageKnownScope = completedPagesDone + page.size
            if (present.isNotEmpty()) {
                val r =
                    TransferPushRunner.run(
                        items = present,
                        isCancelled = isCancelled,
                        transferOne = transferOne,
                        onProgress = { d, _, b, sk, f, sp, _, err ->
                            val now = System.currentTimeMillis()
                            val globalAvg = if (now > startMs) (bytesTotal + b) * 1000L / (now - startMs) else 0L
                            val curDone = (completedPagesDone + skippedThisPage + d).coerceAtMost(pageKnownScope)
                            onProgress(curDone, pageKnownScope, bytesTotal + b, pcSkippedTotal + skippedThisPage + sk, failedAll.size + f, sp, globalAvg, err ?: fatalError)
                        },
                    )
                pushedTotal += (r.done - r.skipped - r.failedCount).coerceAtLeast(0)
                pcSkippedTotal += r.skipped
                bytesTotal += r.bytes
                failedAll.addAll(r.failed)
                if (!r.fatalError.isNullOrBlank()) {
                    fatalError = r.fatalError
                    fatalCount = r.failedCount.coerceAtLeast(1)
                }
            }
            completedPagesDone += page.size
            val finishedDone = completedPagesDone
            val nowMs = System.currentTimeMillis()
            val finalAvg = if (nowMs > startMs) bytesTotal * 1000L / (nowMs - startMs) else 0L
            onProgress(finishedDone, finishedDone, bytesTotal, alreadyOnPc, failedAll.size, 0L, finalAvg, fatalError)
        }
        val endMs = System.currentTimeMillis()
        return TransferPushPlanResult(
            processedCount = completedPagesDone,
            pushedCount = pushedTotal,
            skippedCount = pcSkippedTotal,
            alreadyOnPc = alreadyOnPc,
            failedCount = maxOf(failedAll.size, fatalCount),
            bytes = bytesTotal,
            avgSpeed = if (endMs > startMs) bytesTotal * 1000L / (endMs - startMs) else 0L,
            fatalCount = if (fatalError != null) maxOf(1, fatalCount) else 0,
            fatalError = fatalError,
            cancelled = isCancelled(),
            failedItems = failedAll,
        )
    }
}
