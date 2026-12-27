package com.dhhxfggg.pjm.domain.util

/**
 * 各条多动作操作链路的阶段边界（累计百分比，升序，最后一项固定为 1f）。
 *
 * 只在这里维护一份：领域层上报进度与界面分段着色使用同一组边界。
 */
internal object ProgressChains {
    /**
     * 入库：读取/物化/合并分卷 0–6%，解压/解密/写入 6–84%，写库提交 84–94%，刷新收尾 94–100%。
     * 字节比例只填到本段 95%，真正完成由阶段事件确认，只有全部动作结束才到 100%。
     */
    val INGESTION: List<Float> = listOf(0.06f, 0.84f, 0.94f, 1f)

    /**
     * 加密/混淆导出：加密写入容器 0–88%，写索引与收尾 88–100%。
     * 只有整条打包链路真正返回后才允许到 100%。
     */
    val ENCRYPT: List<Float> = listOf(0.88f, 1f)

    /**
     * B站缓存/已合并视频导入：逐条合并入库 0–82%，清理空目录 82–94%，最终完成 94–100%。
     * 最后一条导入完成时只到 82%，清理结束才到 94%，全部收尾后才到 100%。
     */
    val BILI_IMPORT: List<Float> = listOf(0.82f, 0.94f, 1f)
}

/**
 * 把一个任务的阶段进度映射到顶部进度条：每次上报都带齐阶段边界，
 * 避免同一 taskId 沿用上一次任务残留的旧分段。
 */
internal class ChainReporter(
    private val taskId: String,
    private val bounds: List<Float>,
) {
    private val tracker = ChainProgress.Tracker(bounds)

    fun report(
        stage: Int,
        local: Float,
        message: String,
    ) {
        CabinetManager.updateProgress(tracker.report(stage, local), message, taskId = taskId, stages = bounds)
    }

    fun complete(message: String) {
        CabinetManager.updateProgress(tracker.complete(), message, taskId = taskId, stages = bounds)
    }
}
