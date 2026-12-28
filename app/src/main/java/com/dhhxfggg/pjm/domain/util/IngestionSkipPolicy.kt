package com.dhhxfggg.pjm.domain.util

import com.dhhxfggg.pjm.data.model.TakeoverStatus

/**
 * 「这次导入要不要跳过」的判定，纯逻辑便于单测。
 *
 * 背景：分享导入与接管服务共用一张 `takeover_jobs` 账本，账本里的行表示
 * 「这个路径已被接管通道处理过」。只要查到行就跳过、不看状态是不行的：
 * `DELETE_FAILED`（已入库、但原图还在相册）的文件会因此无法再导入，
 * 而界面把跳过数固定写成 0 —— 用户看到的是「成功 0 · 跳过 0」的静默失败。
 */
internal object IngestionSkipPolicy {
    /** 与接管扫描引擎一致：PENDING 超过这个时长视为进程被杀的残留，允许重新入库 */
    private const val STALE_PENDING_MS = 10L * 60 * 1000

    /**
     * 本进程首次加载本类时的墙钟时刻。账本行的 createdAt 也是墙钟，两者同基准可比。
     * 早于这个时刻的 PENDING 一定是**上次进程残留**（本进程不可能在加载前登记过），
     * 必须自愈，否则被杀后 10 分钟内重分享同一文件会被静默跳过（用户只看到「跳过 1」）。
     */
    private val processStartedWallClock: Long = System.currentTimeMillis()

    /**
     * 账本里已有该路径时，本次分享导入是否应当跳过。
     *
     * ### 为什么只拦「正在处理中」的那一种
     *
     * 库内文件按 UUID 命名，重复导入**不会覆盖既有条目**；
     * 库里还有「清除重复内容」与内容指纹查重负责去重。
     * 换句话说：**重复导入本身是安全的**，没有理由为它拦下用户的请求。
     *
     * 旧实现对 `IMPORTED` / `IMPORT_FAILED` 一律跳过，于是：
     *
     * - 用户在 PJM 里删掉了某个文件（删的是库内副本，**账本行原封不动**），
     *   再从同一个路径导入同一份文件 → 账本还是 `IMPORTED` → 被跳过 → 导不进去；
     * - 源文件其实还在（`DELETE_FAILED` 那一类），用户明确要这份文件，却被静默吞掉。
     *
     * 只有一种状态必须拦：**接管服务正在处理这个文件**（`PENDING`）。
     * 那时两条通道会同时写同一个文件，必须只让一条走。
     * 但 `PENDING` 超过 [STALE_PENDING_MS] 就是进程被杀留下的残留，此时源文件
     * 既进不了库也删不掉，用户再分享多少次都是「成功 0 · 跳过 1」—— 也不能拦。
     *
     * @param createdAt 账本行的登记时间（墙钟）；调用方拿不到时传 null，PENDING 按保守口径跳过。
     * @param processStartedAt 本进程首次加载时刻（墙钟），用于区分「本进程登记的 PENDING」
     *   与「上次进程残留的 PENDING」；测试可传入固定值。
     */
    fun shouldSkip(
        status: String?,
        createdAt: Long? = null,
        now: Long = System.currentTimeMillis(),
        processStartedAt: Long = processStartedWallClock,
    ): Boolean {
        if (status == null) return false
        // 只拦「接管服务正在处理」这一种：两条通道同时写同一个文件必须避免。
        if (status != TakeoverStatus.PENDING) return false
        if (createdAt == null) return true
        // 早于本进程加载时刻的 PENDING 必是上次进程残留（本进程不可能在加载前登记过）：
        // 立即自愈，不必等满 10 分钟。晚于它的才是本进程正在处理的，继续拦。
        if (createdAt < processStartedAt) return false
        if (now - createdAt <= STALE_PENDING_MS) return true
        // 崩溃残留的 PENDING：源文件既没进库也没被删，用户重新分享它时
        // 必须重新走完整入库流程，否则这次导入永远进不去。
        return false
    }

    /**
     * 接管扫描遇到账本 PENDING 时，这条记录是否属于崩溃残留、应当删掉占位并重新入库。
     *
     * 与 [shouldSkip] 同一判据的镜像：活跃 PENDING（本进程登记且未超过 10 分钟）必须保留并跳过，
     * 早于本进程、超过 10 分钟或时间未知的残留才回收。单独命名而不是让调用方对 shouldSkip 取反，
     * 避免语义写反导致活跃占位被删除、同一文件重复入库。
     */
    fun shouldReclaimPendingOnScan(
        createdAt: Long?,
        now: Long = System.currentTimeMillis(),
        processStartedAt: Long = processStartedWallClock,
    ): Boolean = createdAt != null && !shouldSkip(TakeoverStatus.PENDING, createdAt, now, processStartedAt)
}
