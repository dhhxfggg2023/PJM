package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.plugin.ipc.RemoteResultChunks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** S23：跨进程大结果的只读分片缓存——有界、按 token 取、可释放。 */
class RemoteResultChunksTest {
    @Test
    fun storedResultCanBeReadInChunksAndReleased() {
        val chunks = RemoteResultChunks(maxEntries = 2)
        val big = "中文🙂" + "x".repeat(450_000)
        val token = chunks.store(big)
        assertEquals(big.length, chunks.lengthOrNull(token))
        val rebuilt = StringBuilder()
        while (rebuilt.length < big.length) {
            val chunk = chunks.read(token, rebuilt.length, 200_000)
            assertTrue(chunk != null && chunk.isNotEmpty())
            rebuilt.append(chunk)
        }
        assertEquals("分片读取必须逐字符还原（含中文与代理对）", big, rebuilt.toString())
        chunks.release(token)
        assertNull("释放后不得再读到", chunks.read(token, 0, 10))
        assertNull("释放后长度也不可得", chunks.lengthOrNull(token))
    }

    @Test
    fun oldestResultIsEvictedWhenLimitExceeded() {
        val chunks = RemoteResultChunks(maxEntries = 2)
        val old = chunks.store("old")
        val keep = chunks.store("keep")
        val fresh = chunks.store("fresh")
        assertNull("超出上限必须淘汰最旧结果，避免被大输出撑爆内存", chunks.read(old, 0, 3))
        assertEquals("keep", chunks.read(keep, 0, 4))
        assertEquals("fresh", chunks.read(fresh, 0, 5))
    }

    @Test
    fun readingBeyondEndReturnsOnlyAvailableChars() {
        val chunks = RemoteResultChunks(maxEntries = 1)
        val token = chunks.store("abcdef")
        assertEquals("ef", chunks.read(token, 4, 100))
        assertEquals("", chunks.read(token, 6, 10))
        assertNull("未知 token 返回 null", chunks.read("missing", 0, 1))
    }
}
