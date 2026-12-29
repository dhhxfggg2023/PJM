package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.transfer.PcFile
import com.dhhxfggg.pjm.domain.transfer.PcFolder
import com.dhhxfggg.pjm.domain.transfer.PushScopePolicy
import com.dhhxfggg.pjm.domain.transfer.TransferIdentityStore
import com.dhhxfggg.pjm.domain.transfer.TransferImportRunner
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 取回防写满熔断：预检不足直接拒开；写盘中跌破底线立即停整批并删掉当前半截分片，已落盘文件保留。 */
class TransferImportSpaceAbortTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun repoEntity(
        name: String,
        size: Long,
        cat: String = "images",
    ) = FileEntity(
        relativePath = "$cat/$name",
        name = name,
        size = size,
        category = cat,
        lastModified = 1700000000000L,
        isImage = true,
        extension = "jpg",
        contentHash = null,
        importedAt = 1700000000000L,
    )

    @Test
    fun insufficientSpaceAtStartAbortsBeforeDownloadingAnything() =
        runBlocking {
            val root = tmp.newFolder("vault")
            val store = TransferIdentityStore(File(tmp.newFolder("cfg"), "ids.properties"))
            val folders = listOf(PcFolder("videos", "2026-03-01", count = 5, size = 50L * 1024 * 1024))
            var downloads = 0
            var hashScheduled = false
            val res =
                TransferImportRunner.run(
                    cabinetRoot = root,
                    partsDir = File(root, ".transfer-tmp"),
                    identityStore = store,
                    chosen = folders,
                    isCancelled = { false },
                    listFiles = { _, _ -> listOf(PcFile("a.mp4", 10 * 1024 * 1024, "2026-03-01")) },
                    loadKnown = { emptySet() },
                    usableBytesExact = { 10L * 1024 * 1024 },
                    totalCapacity = { 64L * 1024 * 1024 * 1024 },
                    downloadToPart = { _, _, _, target, _, _, _ ->
                        downloads++
                        target.writeBytes(ByteArray(1024))
                    },
                    renameAndInsert = { part, finalFile, _ -> check(part.renameTo(finalFile)) },
                    onHashBackfill = { hashScheduled = true },
                    onProgress = { _, _, _, _, _, _, _ -> },
                )
            assertEquals("预检空间不足必须一个文件都不下", 0, downloads)
            assertNotNull(res.fatalError)
            assertFalse(hashScheduled)
            assertEquals(0, res.importedCount)
        }

    @Test
    fun streamCrossingReserveMidFileStopsBatchAndKeepsFinishedFiles() =
        runBlocking {
            val root = tmp.newFolder("vault2")
            val store = TransferIdentityStore(File(tmp.newFolder("cfg2"), "ids.properties"))
            // 选 3 个小文件，预留线用极小值注入模拟「剩一点就跌破底线」
            val folders = listOf(PcFolder("images", "2026-03-01", count = 3, size = 300L))
            var usable = 10_000L
            var attempt = 0
            var hashScheduled = false
            val res =
                TransferImportRunner.run(
                    cabinetRoot = root,
                    partsDir = File(root, ".transfer-tmp"),
                    identityStore = store,
                    chosen = folders,
                    isCancelled = { false },
                    listFiles = { _, _ -> listOf(PcFile("1.jpg", 100L, "2026-03-01"), PcFile("2.jpg", 100L, "2026-03-01"), PcFile("3.jpg", 100L, "2026-03-01")) },
                    loadKnown = { emptySet() },
                    usableBytesExact = { usable },
                    totalCapacity = { 64L * 1024 * 1024 * 1024 },
                    reserveOverrideBytes = 5_000L,
                    downloadToPart = { _, _, _, target, _, onBytes, _ ->
                        attempt++
                        if (attempt == 2) {
                            // 第 2 个文件下载途中空间骤降（模拟系统其它进程占满磁盘）
                            usable = 4_900L
                            target.writeBytes(ByteArray(20))
                            onBytes(20L) // 汇报已写字节，触发流式巡检
                            // 真实下载器在流式检查失败时会中止；测试由 Runner 检查回调或抛出
                        } else {
                            target.writeBytes(ByteArray(100))
                            onBytes(100L)
                        }
                    },
                    renameAndInsert = { part, finalFile, _ -> check(part.renameTo(finalFile)) },
                    onHashBackfill = { hashScheduled = true },
                    onProgress = { _, _, _, _, _, _, _ -> },
                )
            assertEquals("空间跌破底线后必须立即熔断整批，第 3 个文件不许再下", 2, attempt)
            assertEquals(1, res.importedCount)
            assertNotNull(res.fatalError)
            assertTrue("批量结束仍应触发一次统一指纹补齐队列", hashScheduled)
        }

    @Test
    fun epochDayConversionMatchesImportedDayOf() {
        val day = PushScopePolicy.epochDayOfLocalDate("2023-11-14")
        val midnight =
            day.toLong() * 86_400_000L -
                java.util.TimeZone
                    .getDefault()
                    .getOffset(day.toLong() * 86_400_000L)
        assertEquals(FileEntity.importedDayOf(midnight + 3600_000L, midnight), PushScopePolicy.epochDayOfLocalDate("2023-11-14"))
        assertEquals(FileEntity.importedDayOf(midnight - 1L, midnight - 1L), day - 1)
    }
}
