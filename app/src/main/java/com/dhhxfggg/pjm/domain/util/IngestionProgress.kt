package com.dhhxfggg.pjm.domain.util

/**
 * 同一条入库链路的多个动作共享一条分色进度条的进度模型（纯 Kotlin，无 Android 依赖）。
 *
 * 链路：读取/物化/合并分卷 → 解压/解密/写入 → 写库提交 → 刷新收尾。
 * 每个动作独占一段颜色，各自按完成比例填充；总进度是各段按跨度加权之和。
 *
 * 关键不变量：
 * - 任一动作都不会提前显示为填满：字节比例最高只填到该段 95%，真正完成由阶段事件确认；
 * - 总进度单调不减；
 * - **只有 [complete] 才返回 1f**，其余任何时刻（包括等待密码、最后一个字节读完但还没写库/刷新）都小于 1f。
 */
internal class IngestionProgress(
    totalBytes: Long,
    totalUnits: Int,
) {
    data class Snapshot(
        val progress: Float,
        val stages: List<Float>,
        val segments: List<Float>,
    )

    companion object {
        const val STAGE_PREPARE = 0
        const val STAGE_PROCESS = 1
        const val STAGE_COMMIT = 2
        const val STAGE_FINALIZE = 3

        /** 读取/物化/合并分卷 0–6% / 解压解密写入 6–84% / 写库提交 84–94% / 刷新收尾 94–100%。 */
        val STAGE_BOUNDS: List<Float> = ProgressChains.INGESTION

        /** 字节进度在真正完成前最多填到本段的 95%，避免「读完了」被误读成「整段做完了」。 */
        private const val BYTE_FILL_CAP = 0.95f
        private const val FINALIZE_FILL_CAP = 0.99f
        private const val FINISHED_EPSILON = 0.0001f
    }

    private val lock = Any()
    private val bytes = totalBytes.coerceAtLeast(1L)
    private val units = totalUnits.coerceAtLeast(1)
    private val spans = FloatArray(STAGE_BOUNDS.size) { i -> STAGE_BOUNDS[i] - if (i == 0) 0f else STAGE_BOUNDS[i - 1] }
    private val fills = FloatArray(STAGE_BOUNDS.size)
    private var preparedUnits = 0
    private var prepBytes = 0L
    private var processBytes = 0L
    private var finishedUnits = 0
    private var settledUnits = 0
    private var processDone = false
    private var completed = false

    /** 读取/物化/合并分卷阶段上报已读取的源字节数。 */
    fun onPrepareBytes(delta: Long) {
        if (delta <= 0) return
        synchronized(lock) {
            if (completed || processDone) return
            prepBytes += delta
            // 用 maxOf 而不是直接赋值：并发时 onUnitPrepared 可能已把准备段抬高，不能回退
            fills[STAGE_PREPARE] = maxOf(fills[STAGE_PREPARE], (prepBytes.toFloat() / bytes).coerceIn(0f, BYTE_FILL_CAP))
        }
    }

    /** 一个工作单元的准备动作完成（物化/合并分卷结束，或普通文件无需准备）；全部完成才填满读取段。 */
    fun onUnitPrepared() {
        synchronized(lock) {
            if (completed || processDone) return
            preparedUnits = (preparedUnits + 1).coerceAtMost(units)
            fills[STAGE_PREPARE] = maxOf(fills[STAGE_PREPARE], preparedUnits.toFloat() / units).coerceIn(0f, 1f)
        }
    }

    /** 解压/解密/写入阶段上报已处理的字节数。 */
    fun onProcessBytes(delta: Long) {
        if (delta <= 0) return
        synchronized(lock) {
            if (completed || processDone) return
            processBytes += delta
            fills[STAGE_PROCESS] = maxOf(fills[STAGE_PROCESS], (processBytes.toFloat() / bytes).coerceIn(0f, BYTE_FILL_CAP))
        }
    }

    /** 一个工作单元的处理动作真正完成（条目全部写出、解密/解压返回）；全部单元完成才填满处理段。 */
    fun onUnitProcessed() {
        synchronized(lock) {
            if (completed || processDone) return
            finishedUnits = (finishedUnits + 1).coerceAtMost(units)
            if (finishedUnits >= units) finishProcessLocked()
        }
    }

    /** 一个工作单元已落定（写库成功/失败/跳过都算结束），写库段按已落定单元数填充。 */
    fun onUnitSettled() {
        synchronized(lock) {
            if (completed) return
            settledUnits = (settledUnits + 1).coerceAtMost(units)
            fills[STAGE_COMMIT] = maxOf(fills[STAGE_COMMIT], (settledUnits.toFloat() / units).coerceIn(0f, 1f))
        }
    }

    /** 进入收尾动作（刷新索引/清理）；[local] 为收尾动作自身完成度。 */
    fun onFinalizing(local: Float) {
        synchronized(lock) {
            if (completed) return
            finishProcessLocked()
            fills[STAGE_COMMIT] = 1f
            fills[STAGE_FINALIZE] = maxOf(fills[STAGE_FINALIZE], local.coerceIn(0f, FINALIZE_FILL_CAP))
        }
    }

    /** 整条链路真正结束（所有动作都已完成）时调用；这是唯一会返回 1f 的入口。 */
    fun complete(): Snapshot =
        synchronized(lock) {
            completed = true
            fills.fill(1f)
            Snapshot(1f, STAGE_BOUNDS, fills.toList())
        }

    fun snapshot(): Snapshot =
        synchronized(lock) {
            val progress =
                if (completed) {
                    1f
                } else {
                    var total = 0f
                    for (i in fills.indices) total += spans[i] * fills[i]
                    total.coerceIn(0f, 1f - FINISHED_EPSILON)
                }
            Snapshot(progress, STAGE_BOUNDS, fills.toList())
        }

    private fun finishProcessLocked() {
        if (processDone) return
        processDone = true
        fills[STAGE_PREPARE] = 1f
        fills[STAGE_PROCESS] = 1f
    }
}
