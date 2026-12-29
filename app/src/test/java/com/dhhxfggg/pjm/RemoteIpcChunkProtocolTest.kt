package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.plugin.ipc.RemoteIpcPayload
import com.dhhxfggg.pjm.domain.plugin.ipc.RemoteResultChunks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/**
 * S23：隔离进程没有应用私有目录读权限，跨进程大载荷必须改走 Binder 分片，不再依赖临时文件路径。
 */
class RemoteIpcChunkProtocolTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun smallArgsStayInline() {
        val inline = "{\"prompt\":\"hi\"}"
        assertSame(inline, RemoteIpcPayload.refForTransport(inline))
        assertFalse(RemoteIpcPayload.isChunkedRef(inline))
        assertEquals(inline, RemoteIpcPayload.resolveArgs(inline, null))
    }

    @Test
    fun largeArgsUseChunkSourceAndNeverTouchDisk() {
        val dir = File(temp.root, "ipc").apply { mkdirs() }
        val big = "开头" + "中文🙂".repeat(60_000) + "x".repeat(200_000)
        val ref = RemoteIpcPayload.refForTransport(big)
        assertTrue("超限载荷必须标记为 chunk 引用，实际 ${ref.take(30)}", RemoteIpcPayload.isChunkedRef(ref))
        assertEquals("载荷编码不得写任何临时文件", 0, dir.listFiles()?.size ?: 0)
        val source = RemoteIpcPayload.newArgsSource(big)
        assertEquals(big.length, source.length())
        val first = source.readChunk(0, 5)
        assertEquals("不得把代理对拆到两个分片里；前 5 个单位主动缩到完整字符边界", big.substring(0, 4), first)
        assertTrue("单次分片不得超过约定上限", first.length <= RemoteIpcPayload.CHUNK_CHARS)
        assertEquals("分片读取必须逐字符还原（含中文与代理对）", big, RemoteIpcPayload.resolveArgs(ref, source))
    }

    @Test
    fun missingSourceOrTruncatedPayloadIsRejected() {
        val big = "y".repeat(RemoteIpcPayload.INLINE_LIMIT_BYTES + 100)
        val ref = RemoteIpcPayload.refForTransport(big)
        try {
            RemoteIpcPayload.resolveArgs(ref, null)
            fail("缺少载荷来源必须拒绝")
        } catch (_: SecurityException) {
            // expected
        }
        val shortSource = RemoteIpcPayload.newArgsSource("short")
        try {
            RemoteIpcPayload.resolveArgs(ref, shortSource)
            fail("分片长度不足必须报错")
        } catch (_: IOException) {
            // expected
        }
        // 旧的 file:<路径> 载荷形式不再被解释为本地文件
        val outside = File(temp.root, "pjm-ipc-outside.txt").apply { writeText("secret") }
        try {
            RemoteIpcPayload.resolveArgs("file:" + outside.absolutePath, null)
            fail("旧文件引用形式必须拒绝")
        } catch (_: SecurityException) {
            // expected
        }
        assertTrue("被拒绝时不得删除目录外文件", outside.exists())
    }

    @Test
    fun resultRefRoundTripsThroughChunkReaderAndReleasesToken() {
        val chunks = RemoteResultChunks(maxEntries = 2)
        val payload = "{\"ok\":true,\"result\":\"" + "z".repeat(RemoteIpcPayload.INLINE_LIMIT_BYTES + 500) + "\"}"
        assertSame("小结果保持内联", "{\"ok\":true}", RemoteIpcPayload.resolveResult("{\"ok\":true}", resultReader(chunks)))
        val ref = RemoteIpcPayload.resultRef(chunks.store(payload), payload.length)
        assertTrue(RemoteIpcPayload.isResultRef(ref))
        assertEquals(payload, RemoteIpcPayload.resolveResult(ref, resultReader(chunks)))
        assertNull("主进程读完必须释放远端结果，避免插件进程内存被大输出撑爆", chunks.read(RemoteIpcPayload.resultToken(ref), 0, 1))
    }

    private fun resultReader(chunks: RemoteResultChunks) =
        object : RemoteIpcPayload.ResultReader {
            override fun readResultChunk(
                token: String,
                offset: Int,
                maxChars: Int,
            ): String = chunks.read(token, offset, maxChars).orEmpty()

            override fun releaseResult(token: String) {
                chunks.release(token)
            }
        }
}
