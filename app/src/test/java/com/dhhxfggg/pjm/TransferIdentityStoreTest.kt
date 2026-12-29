package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.transfer.TransferIdentityStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 取回文件稳定身份映射：旧文件回退原规则，新取回文件往返身份不丢，临时分片不进库。 */
class TransferIdentityStoreTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun legacyFileWithoutMappingUsesExactLegacyPhysicalStem() {
        val store = TransferIdentityStore(File(tmp.root, "ids.properties"))
        val rel = "images/PJM_20251201_123456789_abcd1234efgh5678.jpg"
        assertEquals("PJM_20251201_123456789_abcd1234efgh5678", TransferIdentityStore.uuidForUpload(rel, store))
        assertNull(store.get(rel))
    }

    @Test
    fun roundTrippedFileInheritsOriginUuidAndPersistsAcrossInstances() {
        val f = File(tmp.root, "ids.properties")
        val store = TransferIdentityStore(f)
        val rel = "images/5f3b9d21-aaaa-bbbb-cccc-1234567890ab.jpg"
        val id = store.rememberImported(rel, "abcd1234efgh5678", "images", "a.jpg", 100L, "2025-12-01")
        assertEquals("abcd1234efgh5678", id)
        val reopened = TransferIdentityStore(f)
        assertEquals("取回落盘后即使重启进程也必须保持同一个身份", "abcd1234efgh5678", TransferIdentityStore.uuidForUpload(rel, reopened))
    }

    @Test
    fun missingOriginUuidFallsBackToDeterministicContentIdentity() {
        val store = TransferIdentityStore(File(tmp.root, "ids.properties"))
        val rel = "videos/11111111-2222-3333-4444-555555555555.mp4"
        val first = store.rememberImported(rel, null, "videos", "同名视频.mp4", 4096L, "2025-11-01")
        assertTrue("确定性身份需非空且不带随机性: $first", first.isNotBlank())
        val second = store.rememberImported(rel, null, "videos", "同名视频.mp4", 4096L, "2025-11-01")
        assertEquals("同一相对路径重复登记必须得到同一个 ID", first, second)
        assertEquals(first, TransferIdentityStore.fallbackUuid("videos", "同名视频.mp4", 4096L, "2025-11-01"))
        assertTrue(TransferIdentityStore.fallbackUuid("videos", "同名视频.mp4", 4096L, "2025-11-01") != TransferIdentityStore.fallbackUuid("videos", "同名视频.mp4", 4097L, "2025-11-01"))
    }

    @Test
    fun cleanupOnlyRemovesExpiredPartFilesAndNeverTouchFreshOnes() {
        val dir = File(tmp.root, "parts").apply { mkdirs() }
        val now = System.currentTimeMillis()
        val old =
            File(dir, "old${'$'}TRANSFER_PART.part").apply {
                writeBytes(byteArrayOf(1))
                setLastModified(now - 48L * 3600 * 1000)
            }
        val fresh =
            File(dir, "fresh${'$'}TRANSFER_PART.part").apply {
                writeBytes(byteArrayOf(2))
                setLastModified(now - 10_000L)
            }
        val other =
            File(dir, "unrelated.txt").apply {
                writeBytes(byteArrayOf(3))
                setLastModified(now - 90L * 24 * 3600 * 1000)
            }
        val removed = TransferIdentityStore.cleanupStaleDownloadParts(dir, 24L * 3600 * 1000, now)
        assertEquals(1, removed)
        assertFalse(old.exists())
        assertTrue("进行中的续传分片绝不能被清掉", fresh.exists())
        assertTrue(other.exists())
    }
}
