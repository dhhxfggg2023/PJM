package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.MAX_LOCAL_ATTACHMENT_BYTES
import com.dhhxfggg.pjm.domain.ai.readBytesCapped
import com.dhhxfggg.pjm.domain.util.formatMemorySnapshot
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files

/**
 * 聊天附件有界读取的回归测试。
 *
 * 旧实现对所有 URI/文件直接 `readBytes()`：选一个几百 MB 的文件进聊天就会被整块读进堆直接 OOM。
 * 新实现边读边计数，超过上限立即返回 null —— 不分配更大的数组，也不返回截断内容。
 */
class AttachmentBytesCappedTest {
    @Test
    fun streamUnderLimitIsReadCompletely() {
        val body = ByteArray(1000) { (it % 251).toByte() }
        val bytes = ByteArrayInputStream(body).readBytesCapped(maxBytes = 2000)
        assertNotNull(bytes)
        assertArrayEquals(body, bytes)
    }

    @Test
    fun streamExactlyAtLimitIsAccepted() {
        val body = "A".repeat(100).toByteArray()
        val bytes = ByteArrayInputStream(body).readBytesCapped(maxBytes = 100)
        assertNotNull("恰好等于上限应当接受", bytes)
        assertEquals(100, bytes!!.size)
    }

    @Test
    fun streamOverLimitReturnsNullWithoutTruncating() {
        val body = ByteArray(101) { 1 }
        assertNull("超过上限 1 字节就必须拒收，不能返回被截断的前段", ByteArrayInputStream(body).readBytesCapped(maxBytes = 100))
    }

    @Test
    fun hugeStreamIsRejectedEarlyWithSingleByteReads() {
        // 模拟一个每次只吐 1 字节的流：超过上限后必须立刻停止读取并返回 null
        var readCalls = 0
        val slow =
            object : InputStream() {
                override fun read(): Int {
                    readCalls++
                    return 7
                }
            }
        assertNull(slow.readBytesCapped(maxBytes = 10))
        // 读取实现用 64KB 缓冲：最坏只消费一个缓冲的量（65536 次单字节读）就会超限返回，不会把无限长流读干。
        assertTrue("超限后应停止读取，实际读了 $readCalls 次", readCalls <= 64 * 1024)
    }

    @Test
    fun fileOverLimitRejectedBySizeBeforeReading() {
        val file = Files.createTempFile("pjm-capped-", ".bin").toFile()
        try {
            file.writeBytes(ByteArray(200) { 3 })
            assertNull("文件长度已超限时不应读入内存", file.readBytesCapped(maxBytes = 100))
            assertEquals(200, file.readBytesCapped(maxBytes = 200)?.size)
            assertNotNull("上限内的文件正常返回", file.readBytesCapped(maxBytes = 201))
        } finally {
            file.delete()
        }
    }

    @Test
    fun emptyStreamGivesEmptyArrayAndMissingFileGivesNull() {
        assertEquals(0, ByteArrayInputStream(ByteArray(0)).readBytesCapped(maxBytes = 10)?.size)
        assertNull(File("no-such-pjm-file-" + System.nanoTime()).readBytesCapped(maxBytes = 10))
    }

    @Test
    fun defaultCapIs32MbAndWiringUsesCappedReads() {
        assertEquals(32L * 1024 * 1024, MAX_LOCAL_ATTACHMENT_BYTES)

        fun read(path: String) = File("src/main/java/com/dhhxfggg/pjm/$path").readText(Charsets.UTF_8)
        val pending = read("ui/screen/chat/ChatPendingAttachments.kt")
        val preparer = read("domain/ai/ChatAttachmentPreparer.kt")
        val store = read("domain/ai/ChatAttachmentStore.kt")
        val image = read("domain/ai/ChatImageStore.kt")
        assertTrue("readPickedBytes 必须用有界读取", pending.contains("openInputStream(uri)?.use { it.readBytesCapped() }"))
        assertTrue("相册选图必须过滤超限原图", pending.contains("meta.second > MAX_LOCAL_ATTACHMENT_BYTES") && read("ui/screen/chat/ChatScreen.kt").contains("resolveAlbumPicks(context, uris)"))
        assertTrue("库内附件必须用有界读取", preparer.contains("locate(relativePath)?.readBytesCapped()"))
        assertFalse("附件存储不得再直接 readBytes()", store.contains(".readBytes()"))
        assertFalse("聊天附图不得再直接 readBytes()", image.contains(".readBytes()"))
        assertTrue("文本内联只读文件头，不整本读入", preparer.contains("readCabinetHead(out.relativePath, TEXT_INLINE_BYTES.toLong())"))
    }

    @Test
    fun formatSnapshotExistsForLoggerTests() {
        assertEquals("Memory: 50MB / 80MB", formatMemorySnapshot(totalMb = 80, freeMb = 30))
    }
}
