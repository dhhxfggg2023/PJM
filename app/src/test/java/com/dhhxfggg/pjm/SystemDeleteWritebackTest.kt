package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.service.SystemDeleteWriteback
import org.junit.Assert.assertEquals
import org.junit.Test

class SystemDeleteWritebackTest {
    private val candidates = listOf("content://media/a", "content://media/b", "content://media/c")

    @Test
    fun allDeleted_whenNoneExist() {
        val result = SystemDeleteWriteback.partition(candidates) { false }
        assertEquals(candidates, result.deleted)
        assertEquals(emptyList<String>(), result.remaining)
    }

    @Test
    fun partialDelete_onlyDeletedAreWrittenBack() {
        // 返回 true = 文件仍在（用户取消勾选）；b 返回 false = 已删
        val result = SystemDeleteWriteback.partition(candidates) { it != "content://media/b" }
        assertEquals(listOf("content://media/b"), result.deleted)
        assertEquals(listOf("content://media/a", "content://media/c"), result.remaining)
    }

    @Test
    fun noneDeleted_whenAllStillExist() {
        val result = SystemDeleteWriteback.partition(candidates) { true }
        assertEquals(emptyList<String>(), result.deleted)
        assertEquals(candidates, result.remaining)
    }

    @Test
    fun emptyCandidates_produceEmptyResult() {
        val result = SystemDeleteWriteback.partition(emptyList()) { false }
        assertEquals(emptyList<String>(), result.deleted)
        assertEquals(emptyList<String>(), result.remaining)
    }

    @Test
    fun checkFailure_isTreatedAsStillExisting() {
        val result =
            SystemDeleteWriteback.partition(candidates) { uri ->
                if (uri == "content://media/c") throw IllegalStateException("provider gone")
                false
            }
        assertEquals(listOf("content://media/a", "content://media/b"), result.deleted)
        assertEquals(listOf("content://media/c"), result.remaining)
    }
}
