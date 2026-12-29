package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.transfer.PushJobItem
import com.dhhxfggg.pjm.domain.transfer.TransferErrorKind
import com.dhhxfggg.pjm.domain.transfer.TransferPushRunner
import com.dhhxfggg.pjm.domain.transfer.TransferUploadException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 上传中断恢复：瞬时失败统一补传、致命错误立即熔断、取消不算失败。 */
class TransferPushRunnerTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun item(n: Int): PushJobItem {
        val f = File(tmp.root, "f$n.bin").apply { writeBytes(ByteArray(100)) }
        val e = FileEntity(relativePath = "images/f$n.bin", name = "f$n.bin", size = 100L, category = "images", lastModified = 1L, isImage = true, extension = "bin", contentHash = null, importedAt = 1L)
        return PushJobItem(e, f, "2026-01-01", "f$n.bin", "u$n")
    }

    @Test
    fun transientDisconnectIsRetriedAtEndOfRoundAndRecovers() =
        runBlocking {
            val attempts = mutableMapOf<String, Int>()
            val r =
                TransferPushRunner.run(
                    items = listOf(item(1), item(2), item(3)),
                    retryRounds = 2,
                    retryDelayMs = 0L,
                    isCancelled = { false },
                    sleep = {},
                    transferOne = { job, _, _, _ ->
                        val n = (attempts[job.uuid] ?: 0) + 1
                        attempts[job.uuid] = n
                        if (job.uuid == "u2" && n == 1) throw java.io.IOException("Connection reset")
                        true
                    },
                    onProgress = { _, _, _, _, _, _, _, _ -> },
                )
            assertEquals(3, r.done)
            assertEquals(0, r.failedCount)
            assertNull(r.fatalError)
            assertFalse(r.cancelled)
            assertEquals("u2 第一轮失败、补传轮成功，总共尝试 2 次", 2, attempts["u2"])
            assertEquals(1, attempts["u1"])
        }

    @Test
    fun persistentFailureKeepsRetryCapAndReportsFailure() =
        runBlocking {
            val attempts = mutableMapOf<String, Int>()
            val r =
                TransferPushRunner.run(
                    items = listOf(item(1), item(2)),
                    retryRounds = 2,
                    retryDelayMs = 0L,
                    isCancelled = { false },
                    sleep = {},
                    transferOne = { job, _, _, _ ->
                        attempts[job.uuid] = (attempts[job.uuid] ?: 0) + 1
                        if (job.uuid == "u1") throw java.io.IOException("timeout")
                        false
                    },
                    onProgress = { _, _, _, _, _, _, _, _ -> },
                )
            assertEquals("首轮 1 次 + 最多 2 轮补传 = 3 次，不死循环", 3, attempts["u1"])
            assertEquals(1, r.failedCount)
            assertEquals(
                "u1",
                r.failed
                    .single()
                    .item.uuid,
            )
            assertEquals(2, r.done)
        }

    @Test
    fun fatalDiskOrAuthErrorAbortsRemainingThousandFilesImmediately() =
        runBlocking {
            val called = mutableListOf<String>()
            val r =
                TransferPushRunner.run(
                    items = (1..5000).map { item(it) },
                    retryRounds = 2,
                    retryDelayMs = 0L,
                    isCancelled = { false },
                    sleep = {},
                    transferOne = { job, _, _, _ ->
                        called.add(job.uuid)
                        if (job.uuid == "u3") throw TransferUploadException(TransferErrorKind.FATAL_DISK, "电脑可用磁盘空间不足")
                        false
                    },
                    onProgress = { _, _, _, _, _, _, _, _ -> },
                )
            assertEquals("第 3 个遇到盘满后绝不能把剩下 4997 个再传一遍", listOf("u1", "u2", "u3"), called)
            assertNotNull(r.fatalError)
            assertTrue(r.fatalError!!.contains("磁盘空间不足"))
            assertEquals(3, r.done)
            assertFalse(r.cancelled)
        }

    @Test
    fun userCancelIsNotCountedAsFailureAndSkipsRetryRounds() =
        runBlocking {
            var cancelFlag = false
            val attempts = mutableListOf<String>()
            val r =
                TransferPushRunner.run(
                    items = listOf(item(1), item(2), item(3)),
                    retryRounds = 2,
                    retryDelayMs = 0L,
                    isCancelled = { cancelFlag },
                    sleep = {},
                    transferOne = { job, _, _, _ ->
                        attempts.add(job.uuid)
                        cancelFlag = true
                        throw java.io.IOException("Socket closed")
                    },
                    onProgress = { _, _, _, _, _, _, _, _ -> },
                )
            assertTrue(r.cancelled)
            assertEquals(0, r.failedCount)
            assertEquals(listOf("u1"), attempts)
        }
}
