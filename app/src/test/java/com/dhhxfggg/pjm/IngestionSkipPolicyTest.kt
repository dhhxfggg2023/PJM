package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.data.model.TakeoverStatus
import com.dhhxfggg.pjm.domain.util.IngestionSkipPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「接管账本里有记录时，分享导入要不要跳过」的判定。
 *
 * 真实故障：用户接管了一批图，入库成功但原图删不掉（DELETE_FAILED）。
 * 他再从相册分享这些图导入 → 旧实现查到账本行就跳过，且界面把跳过数写成 0 →
 * 「成功 0 · 跳过 0」，文件既没进库也没有任何提示。
 */
class IngestionSkipPolicyTest {
    @Test
    fun imported_isSkipped() {
        // 已入库且原文件已删：源文件多半已不存在，再导只会误报失败
        assertTrue(IngestionSkipPolicy.shouldSkip(TakeoverStatus.IMPORTED))
    }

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
            ),
        )
    }

    @Test
    fun importFailed_isSkipped() {
        // 由接管通道自己重试；分享侧再试一次会重复记失败
        assertTrue(IngestionSkipPolicy.shouldSkip(TakeoverStatus.IMPORT_FAILED))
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
    fun unknownStatus_isSkipped() {
        // 未知状态按「已处理」保守处理：宁可少导一次，也不要在源文件已删时误报失败
        assertTrue(IngestionSkipPolicy.shouldSkip("some_future_status"))
    }
}
