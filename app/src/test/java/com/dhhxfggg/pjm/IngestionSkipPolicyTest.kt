package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.data.model.TakeoverStatus
import com.dhhxfggg.pjm.domain.util.IngestionSkipPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「接管账本里有记录时，分享导入要不要跳过」的判定。
 *
 * ### 缺陷背景
 *
 * 旧实现对账本里的**收尾状态**（IMPORTED / IMPORT_FAILED）一律跳过。
 * 后果是用户在 PJM 里删掉了文件之后，再也导不进同一份文件：
 *
 * - PJM 里删的是**库内副本**，账本 takeover_jobs 的行原封不动（仍是 IMPORTED）；
 * - 库内文件按 UUID 命名，重复导入不会覆盖既有条目；
 * - 库里另有「清除重复内容」与内容指纹查重负责去重。
 *
 * 也就是说重复导入本身是安全的，拦下它没有收益，只有损失：
 * 用户明确要的导入被静默吞掉，界面还显示「成功 0 · 跳过 1」。
 *
 * ### 现在只拦一种
 *
 * PENDING —— 接管服务**正在处理**这个文件。两条通道同时写同一个文件必须避免。
 * 但超过门限的 PENDING 是进程被杀留下的残留，此时源文件既进不了库也删不掉，
 * 用户再分享多少次都是「成功 0 · 跳过 1」，也不能拦。
 */
class IngestionSkipPolicyTest {
    @Test
    fun pending_isSkipped() {
        // 接管服务正在处理同一文件：两条通道不能同时写
        assertTrue(IngestionSkipPolicy.shouldSkip(TakeoverStatus.PENDING))
    }

    @Test
    fun freshPending_isSkipped() {
        val now = System.currentTimeMillis()
        assertTrue(
            IngestionSkipPolicy.shouldSkip(
                status = TakeoverStatus.PENDING,
                createdAt = now - 60_000L,
                now = now,
                // 进程 5 分钟前启动，这条 PENDING 是本进程 1 分钟前登记的 → 正在处理，跳过
                processStartedAt = now - 5 * 60_000L,
            ),
        )
    }

    @Test
    fun stalePending_isNotSkipped() {
        // 进程被杀后残留的 PENDING 不能永久挡住文件：用户再次分享必须能重新入库
        val now = System.currentTimeMillis()
        assertFalse(
            IngestionSkipPolicy.shouldSkip(
                status = TakeoverStatus.PENDING,
                createdAt = now - 11 * 60_000L,
                now = now,
                processStartedAt = now - 12 * 60_000L,
            ),
        )
    }

    @Test
    fun pendingFromPreviousProcess_isNotSkippedImmediately() {
        // 核心新场景：进程被杀后 30 秒就重启，账本里的 PENDING 是**上次进程**登记的
        // （createdAt 早于本进程启动时刻）。必须立即自愈，不能因为「还不到 10 分钟」静默跳过。
        val now = System.currentTimeMillis()
        assertFalse(
            "上次进程残留的 PENDING 即使很新也必须自愈，不能让用户看到『跳过 1』",
            IngestionSkipPolicy.shouldSkip(
                status = TakeoverStatus.PENDING,
                createdAt = now - 30_000L,
                now = now,
                processStartedAt = now - 5_000L, // 本进程 5 秒前才启动，这条 PENDING 早于它
            ),
        )
    }

    @Test
    fun imported_isNotSkipped() {
        // 关键用例：用户在 PJM 里删掉了这个文件，再导入时必须能导进去。
        // 账本行仍是 IMPORTED（删的是库内副本，账本不联动），
        // 旧实现在这里跳过 —— 用户再也导不进同一份文件。
        assertFalse(
            "已入库的文件在 PJM 里删掉后必须能重新导入（库内按 UUID 命名，重复导入安全）",
            IngestionSkipPolicy.shouldSkip(TakeoverStatus.IMPORTED),
        )
    }

    @Test
    fun importFailed_isNotSkipped() {
        // 接管入库失败意味着文件还在，用户主动分享就是要这份文件
        assertFalse(
            "接管失败的文件必须能由分享路径重新导入",
            IngestionSkipPolicy.shouldSkip(TakeoverStatus.IMPORT_FAILED),
        )
    }

    @Test
    fun deleteFailed_isNotSkipped() {
        // 关键用例：已入库但原文件还在。用户再次导入说明他要这份文件，不能吞掉请求。
        assertFalse(IngestionSkipPolicy.shouldSkip(TakeoverStatus.DELETE_FAILED))
    }

    @Test
    fun noRecord_isNotSkipped() {
        assertFalse(IngestionSkipPolicy.shouldSkip(null))
    }

    @Test
    fun unknownStatus_isNotSkipped() {
        // 未知状态不能当成「已处理」：宁可多导一次（重复导入安全），
        // 也不要静默吞掉用户的导入请求。
        assertFalse(
            "未知状态不应跳过：重复导入安全，静默吞掉请求不安全",
            IngestionSkipPolicy.shouldSkip("some_future_status"),
        )
    }
}
