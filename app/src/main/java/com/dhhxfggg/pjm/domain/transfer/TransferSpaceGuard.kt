package com.dhhxfggg.pjm.domain.transfer

/**
 * 手机取回（电脑→手机）磁盘安全底线（纯逻辑，不依赖 Android，可独立 JVM 测试）。
 *
 * 为什么必须有底线：手机剩余空间一旦被传输写到接近 0，最先出事的不是传输本身，
 * 而是系统日志/SQLite WAL/微信/相机全部报 ENOSPC，甚至触发系统低存储保护卡死。
 * 因此：
 * 1. 底线 = max(2 GB, 分区总容量 × 1%)，任何时刻可用空间都不允许低于这条线；
 * 2. 开始前先按已选文件夹总量做预检，不够就整批拒绝并告知还差多少；
 * 3. 每个文件落盘前检查 `可用 - 文件大小 >= 底线`，下载流每写 16MB 再查一次实时可用空间；
 * 4. usableBytes <= 0 表示系统报不出可用空间（部分虚拟文件系统），宁可放行也不锁死全部写入。
 */
object TransferSpaceGuard {
    const val BASE_RESERVE_BYTES: Long = 2L * 1024 * 1024 * 1024
    const val STREAM_CHECK_INTERVAL_BYTES: Long = 16L * 1024 * 1024

    fun reserveBytes(totalCapacityBytes: Long): Long {
        if (totalCapacityBytes <= 0L) return BASE_RESERVE_BYTES
        return maxOf(BASE_RESERVE_BYTES, totalCapacityBytes / 100L)
    }

    data class Precheck(
        val ok: Boolean,
        val shortByBytes: Long,
        val reason: String?,
    )

    fun precheck(
        usableBytes: Long,
        reserveBytes: Long,
        incomingBytes: Long,
    ): Precheck {
        if (usableBytes <= 0L) return Precheck(true, 0L, null)
        val incoming = incomingBytes.coerceAtLeast(0L)
        val after = usableBytes - incoming
        if (after >= reserveBytes) return Precheck(true, 0L, null)
        val short = reserveBytes - after
        val reason =
            "手机磁盘空间不足：本批需要约 " + formatSize(incoming) +
                "，手机当前可用 " + formatSize(usableBytes) +
                "（需为系统保留 " + formatSize(reserveBytes) + "），还差约 " + formatSize(short) +
                "，请减少勾选的日期或分类后再取回"
        return Precheck(false, short, reason)
    }

    /** 写下一个文件前检查：写完后剩余空间仍不得低于底线。 */
    fun canWriteNext(
        usableBytes: Long,
        reserveBytes: Long,
        nextFileBytes: Long,
    ): Boolean {
        if (usableBytes <= 0L) return true
        val need = nextFileBytes.coerceAtLeast(0L)
        // 防溢出：need >= usable 直接不通过（除非 usable==0）
        if (need >= usableBytes) return false
        return (usableBytes - need) >= reserveBytes
    }

    fun isStreamSpaceStillSafe(
        usableBytes: Long,
        reserveBytes: Long,
    ): Boolean = usableBytes <= 0L || usableBytes >= reserveBytes

    fun formatSize(bytes: Long): String {
        val b = bytes.coerceAtLeast(0L)
        val gb = 1024.0 * 1024 * 1024
        val mb = 1024.0 * 1024
        return if (b >= gb) String.format(java.util.Locale.US, "%.2f GB", b / gb) else String.format(java.util.Locale.US, "%.0f MB", b / mb)
    }

    fun streamAbortMessage(reserveBytes: Long): String = "手机磁盘空间不足：剩余空间已逼近系统安全底线（需保留 " + formatSize(reserveBytes) + "），已安全停止取回并清理未完成分片，已下载的文件已保留"
}
