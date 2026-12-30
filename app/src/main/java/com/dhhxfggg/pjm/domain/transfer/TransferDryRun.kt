package com.dhhxfggg.pjm.domain.transfer

/**
 * 传输差异预览（Dry-run，功能 5）的纯逻辑与协议常量。
 *
 * 发到电脑前按已推送账本（category|uuid）与 PC 端 `/api/pc/diff` 统计
 * 「新增 X 个 / 已存在跳过 Y 个 / 预计字节 Z / 磁盘异常 W 个」。
 * 旧版 PJM-Link 没有 `/api/pc/diff`（404）时返回 null，调用方平滑降级为原流程。
 */
object TransferDryRun {
    const val ENDPOINT = "/api/pc/diff"

    data class Item(
        val key: String,
        val size: Long,
        val existsOnPc: Boolean = false,
        val missingLocally: Boolean = false,
    )

    data class Summary(
        val newCount: Int,
        val skipCount: Int,
        val totalBytes: Long,
        val problemCount: Int,
        val supported: Boolean = true,
    ) {
        val wouldTransferBytes: Long get() = totalBytes

        companion object {
            val UNAVAILABLE = Summary(0, 0, 0, 0, supported = false)
        }
    }

    /** 按 PC 端差异应答计算预览；[diffKeys] 为服务端回报的已存在键集合。 */
    fun summarize(
        local: List<Item>,
        diffKeys: Set<String>,
        pcFreeBytes: Long = -1L,
    ): Summary {
        var newCount = 0
        var skipCount = 0
        var bytes = 0L
        var problemCount = 0
        for (item in local) {
            if (item.missingLocally) {
                problemCount++
                continue
            }
            if (item.existsOnPc || item.key in diffKeys) {
                skipCount++
            } else {
                newCount++
                bytes += item.size.coerceAtLeast(0L)
            }
        }
        if (pcFreeBytes >= 0 && bytes > pcFreeBytes) problemCount++
        return Summary(newCount, skipCount, bytes, problemCount)
    }
}
