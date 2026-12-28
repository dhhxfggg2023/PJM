package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.util.IngestionSkipPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 接管扫描遇到账本 PENDING 时的决策契约。
 *
 * S10a 引入的回归：shouldSkip 对活跃 PENDING 返回 true（手动分享应跳过），
 * 接管扫描却把 true 当成崩溃残留去删占位并重新入库，导致活跃 PENDING 的文件被再次导入。
 */
class TakeoverPendingReclaimTest {
    @Test
    fun activePendingFromCurrentProcessIsNotReclaimed() {
        val now = 1_000_000L
        val processStart = now - 60_000L
        assertTrue("活跃 PENDING 手动分享必须跳过", IngestionSkipPolicy.shouldSkip("pending", createdAt = now - 1_000L, now = now, processStartedAt = processStart))
        assertFalse("活跃 PENDING 接管扫描不得回收重导", IngestionSkipPolicy.shouldReclaimPendingOnScan(createdAt = now - 1_000L, now = now, processStartedAt = processStart))
    }

    @Test
    fun staleOrPreviousProcessPendingIsReclaimed() {
        val now = 1_000_000L
        val processStart = now - 100_000L
        assertFalse(IngestionSkipPolicy.shouldSkip("pending", createdAt = processStart - 1L, now = now, processStartedAt = processStart))
        assertTrue("上次进程残留的 PENDING 应清理并重新入库", IngestionSkipPolicy.shouldReclaimPendingOnScan(createdAt = processStart - 1L, now = now, processStartedAt = processStart))
        assertTrue("超过 10 分钟的崩溃残留 PENDING 应清理并重新入库", IngestionSkipPolicy.shouldReclaimPendingOnScan(createdAt = now - 11 * 60_000L, now = now, processStartedAt = now - 2 * 60_000L))
        assertFalse(IngestionSkipPolicy.shouldReclaimPendingOnScan(createdAt = null, now = now, processStartedAt = processStart))
    }

    @Test
    fun scanEngineUsesExplicitReclaimDecisionInsteadOfRawSkip() {
        val source = File("src/main/java/com/dhhxfggg/pjm/domain/service/TakeoverScanEngine.kt").readText()
        assertTrue("媒体通道 PENDING 分支必须调用显式回收判定", source.contains("IngestionSkipPolicy.shouldReclaimPendingOnScan(existing.createdAt)"))
        assertFalse("不得再把 shouldSkip 的 true（应跳过）当成回收条件", source.contains("if (IngestionSkipPolicy.shouldSkip(TakeoverStatus.PENDING, existing.createdAt))"))
    }
}
