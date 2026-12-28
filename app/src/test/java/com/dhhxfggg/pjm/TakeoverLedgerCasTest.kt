package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.data.db.TakeoverJobDao
import com.dhhxfggg.pjm.data.model.TakeoverStatus
import com.dhhxfggg.pjm.domain.util.IngestionSkipPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 接管账本 PENDING 过期单一口径与 CAS 原语契约。 */
class TakeoverLedgerCasTest {
    @Test
    fun stalePendingPolicyIsUnifiedAndAlignedWithProcessClock() {
        val now = 1_000_000L
        val processStart = now - 100_000L
        assertTrue("本进程刚登记的 PENDING 必须拦住并发导入", IngestionSkipPolicy.shouldSkip(TakeoverStatus.PENDING, now - 1_000L, now, processStart))
        assertFalse("上次进程残留 PENDING 立即自愈", IngestionSkipPolicy.shouldSkip(TakeoverStatus.PENDING, processStart - 1L, now, processStart))
        assertFalse("超过 10 分钟的 PENDING 视为崩溃残留", IngestionSkipPolicy.shouldSkip(TakeoverStatus.PENDING, now - 11 * 60_000L, now, processStart))
        assertFalse("DELETE_FAILED 不跳过", IngestionSkipPolicy.shouldSkip(TakeoverStatus.DELETE_FAILED, now, now, processStart))
        assertEquals(TakeoverStatus.PENDING, "pending")
    }

    @Test
    fun daoExposesCompareAndSetPrimitives() {
        val names =
            TakeoverJobDao::class.java.methods
                .map { it.name }
                .toSet()
        assertTrue("必须提供 CAS 状态更新原语", names.contains("updateStatusIfFrom"))
        assertTrue("必须提供带期望状态的删除原语", names.contains("deleteByUriAndStatus"))
    }

    @Test
    fun casQueriesEncodeExpectedStatusInSql() {
        val daoSource = File("src/main/java/com/dhhxfggg/pjm/data/db/TakeoverJobDao.kt").readText()
        assertTrue("CAS 更新必须带 fromStatus 条件", daoSource.contains("status = :fromStatus"))
        assertTrue("CAS 删除必须带 expectedStatus 条件", daoSource.contains("status = :expectedStatus"))
        assertTrue("身份保护 SQL 必须保留非零 size", daoSource.contains("CASE WHEN :size > 0 THEN :size ELSE size END"))
    }
}
