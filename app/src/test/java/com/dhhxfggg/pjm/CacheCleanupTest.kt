package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.util.CacheCleanup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * 清理缓存的行为回归测试。
 *
 * 旧实现有两个名不副实的问题：
 * 1. 设置页显示整个 cacheDir 的大小，但实际只删 reader_pages、pjm_updates 和几个前缀，清完数字不归零；
 * 2. 清理调了 Coil diskCache.clear()，把 filesDir/pjm_thumbnail_cache 里的半持久缩略图也清掉了，
 *    与文案「保留缩略图」相矛盾。
 */
class CacheCleanupTest {
    private lateinit var cacheDir: File

    // 用真实时钟：目录的 lastModified 由文件系统设为当前时间，测试里的「当前」必须与之一致
    private val now = System.currentTimeMillis()
    private val old = now - CacheCleanup.SHARED_TTL_MS - 60_000L

    private fun setUp() {
        cacheDir = Files.createTempDirectory("pjm-cache-cleanup-").toFile()
    }

    private fun tearDown() {
        cacheDir.deleteRecursively()
    }

    private fun file(
        path: String,
        bytes: Int,
        lastModified: Long = now,
    ) = File(cacheDir, path).apply {
        parentFile?.mkdirs()
        writeBytes(ByteArray(bytes) { 7 })
        setLastModified(lastModified)
    }

    private fun withCache(body: () -> Unit) {
        setUp()
        try {
            body()
        } finally {
            tearDown()
        }
    }

    @Test
    fun displayedSizeOnlyCountsWhatClearActuallyDeletes() =
        withCache {
            val reader = file("reader_pages/a.pag", 100)
            val update = file("pjm_updates/new.apk", 200)
            val staleUpdate = file("pjm_updates/old.apk", 120, old)
            val preview = file("pjm_archive_preview/x/f.bin", 300)
            val biliMerge = file("bili_merge_123.mp4", 40)
            val digest = file("digest_abc.tmp", 50)
            val knowledge = file("knowledge_import_abc.pdf", 60)
            // 以下都不该计入「可清理占用」
            val namedShare = file("pjm_named_share/photo.jpg", 5000)
            val freshExport = file("ai_exports/fresh.json", 400, now - 1000L)
            val freshLogExport = file("log_exports/business.log", 400, now - 1000L)
            val unknown = file("something_else.bin", 600)

            // pjm_updates 只清超过 24 小时的陈旧文件：刚下载好的安装包可能正要交给系统安装器
            val expected = 100L + 120 + 300 + 40 + 50 + 60
            assertEquals("显示的可清理大小必须等于真正会删掉的字节数", expected, CacheCleanup.clearableBytes(cacheDir, now))
            assertTrue(reader.exists() && update.exists() && staleUpdate.exists() && preview.exists() && biliMerge.exists() && digest.exists() && knowledge.exists())
            assertTrue("只统计不删除", namedShare.exists() && freshExport.exists() && freshLogExport.exists() && unknown.exists())
        }

    @Test
    fun clearDeletesOnlyRegisteredTempCacheAndReportsFreedBytes() =
        withCache {
            listOf("reader_pages/a.pag", "pjm_archive_preview/x/f.bin", "bili_merge_123.mp4", "ext_idx_1", "rar_entry_2", "digest_abc.tmp", "knowledge_import_u.pdf")
                .forEach { file(it, 64) }
            // 刚下载好的更新安装包（新鲜）：保留，不计入可清理占用
            val freshUpdate = file("pjm_updates/new.apk", 200)
            val namedShare = file("pjm_named_share/photo.jpg", 5000)
            val freshExport = file("ai_exports/fresh.json", 400, now - 1000L)
            val unknown = file("something_else.bin", 600)
            val expected = 64L * 7

            val result = CacheCleanup.clear(cacheDir, now)

            assertEquals(expected, result.freedBytes)
            assertTrue("全部删成功不应有 failedNames", result.failedNames.isEmpty())
            assertEquals("清完后可清理占用必须归零", 0L, CacheCleanup.clearableBytes(cacheDir, now))
            assertTrue("正在分享的规范名副本绝不能删", namedShare.exists())
            assertTrue("24 小时内的新导出副本可能仍被接收方读取，必须保留", freshExport.exists())
            assertTrue("未知文件不猜不删", unknown.exists())
            assertTrue("刚下载好的更新安装包保留给安装器", freshUpdate.exists())
        }

    @Test
    fun staleSharedCopiesAreClearedButFreshOnesAreKept() =
        withCache {
            val staleAi = file("ai_exports/old.json", 700, old)
            val staleLog = file("log_exports/old.log", 800, old)
            val staleDownload = file("ai_download/uuid/placeholder.bin", 900, old)
            // 清理按目录项自身的 mtime 判定；真实残留里目录创建时间也是旧的，这里同步设旧
            staleDownload.parentFile?.setLastModified(old)
            val freshAi = file("ai_exports/new.json", 10, now)
            val freshLog = file("log_exports/new.log", 20, now)
            val freshDownload = file("ai_download/uuid2/placeholder.bin", 30, now)

            assertEquals("只统计超过 24 小时的共享副本", 700L + 800 + 900, CacheCleanup.clearableBytes(cacheDir, now))
            val result = CacheCleanup.clear(cacheDir, now)
            assertEquals(700L + 800 + 900, result.freedBytes)
            assertFalse(staleAi.exists())
            assertFalse(staleLog.exists())
            assertFalse(staleDownload.exists())
            assertTrue("新导出副本保留", freshAi.exists() && freshLog.exists())
            assertTrue("正在进行的 AI 下载保留", freshDownload.exists())
        }

    @Test
    fun inProgressUpdateDownloadIsNeverTouchedEvenIfOld() =
        withCache {
            val apk = file("pjm_updates/pjm_update.apk", 300, old)
            val meta = file("pjm_updates/pjm_update.apk.download", 50, old)
            assertEquals("下载进行中：不计入可清理占用", 0L, CacheCleanup.clearableBytes(cacheDir, now, updatesBusy = true))
            val result = CacheCleanup.clear(cacheDir, now, updatesBusy = true)
            assertEquals(0L, result.freedBytes)
            assertTrue("正在写入的安装包与断点元数据必须保留", apk.exists() && meta.exists())
            // 下载结束后恢复可清理（超过 TTL 的陈旧文件）
            assertEquals(350L, CacheCleanup.clearableBytes(cacheDir, now, updatesBusy = false))
        }

    @Test
    fun failedDeletesAreReportedInsteadOfClaimingSuccess() =
        withCache {
            file("reader_pages/a.pag", 100)
            file("pjm_updates/old.apk", 200, old)
            val result =
                CacheCleanup.clear(cacheDir, now) { f ->
                    // 模拟陈旧的 pjm_updates/old.apk 被占用删不掉，其余正常删
                    if (f.name == "old.apk") false else f.deleteRecursively()
                }
            assertEquals("只计入真正释放的字节", 100L, result.freedBytes)
            assertEquals(listOf("old.apk"), result.failedNames)
            assertTrue(File(cacheDir, "pjm_updates/old.apk").exists())
            assertEquals("删不掉的那份仍计入可清理占用，用户能再次点清理重试", 200L, CacheCleanup.clearableBytes(cacheDir, now))
        }

    @Test
    fun exceptionsFromRemoveAreTreatedAsFailureNotCrash() =
        withCache {
            file("reader_pages/a.pag", 100)
            val result = CacheCleanup.clear(cacheDir, now) { throw IllegalStateException("busy") }
            assertEquals(0L, result.freedBytes)
            assertEquals(listOf("reader_pages"), result.failedNames)
        }

    @Test
    fun missingCacheDirReturnsZeroAndClearsNothing() {
        val missing = File(System.getProperty("java.io.tmpdir"), "pjm-no-such-cache-" + System.nanoTime())
        assertEquals(0L, CacheCleanup.clearableBytes(missing, now))
        val result = CacheCleanup.clear(missing, now)
        assertEquals(0L, result.freedBytes)
        assertTrue(result.failedNames.isEmpty())
    }

    @Test
    fun clearDoesNotTouchPersistedThumbnailAndFingerprintDirectories() =
        withCache {
            val thumbDir = File(cacheDir.parentFile, "thumbnails")
            val fingerprintDir = File(cacheDir.parentFile, "image_fingerprints")
            // 清理器只接受 cacheDir 参数，按设计根本碰不到 filesDir 下的持久目录；
            // 这里做行为佐证：同级目录里的文件在 clear 之后完好无损。
            thumbDir.mkdirs()
            fingerprintDir.mkdirs()
            val thumb = File(thumbDir, "t.jpg").apply { writeBytes(ByteArray(32) { 1 }) }
            val fp = File(fingerprintDir, "f.g32").apply { writeBytes(ByteArray(32) { 2 }) }
            file("reader_pages/a.pag", 64)
            CacheCleanup.clear(cacheDir, now)
            assertTrue(thumb.exists() && fp.exists())
            thumb.delete()
            fp.delete()
            thumbDir.delete()
            fingerprintDir.delete()
        }

    @Test
    fun settingsWiringUsesSharedListAndNeverClearsPersistentCoilDiskCache() {
        fun read(path: String) = File("src/main/java/com/dhhxfggg/pjm/$path").readText(Charsets.UTF_8)
        val screen = read("ui/screen/SettingsScreen.kt")
        val maintenance = read("ui/screen/SettingsMaintenanceSection.kt")
        assertTrue("清理入口必须走 CacheCleanup.clear", screen.contains("CacheCleanup.clear(context.cacheDir, updatesBusy = UpdateController.isDownloading())"))
        assertTrue("统计入口必须走 CacheCleanup.clearableBytes", maintenance.contains("CacheCleanup.clearableBytes(ctx.cacheDir, updatesBusy = UpdateController.isDownloading())"))
        assertFalse("清缓存绝不能清 Coil 磁盘缩略图（与保留缩略图的文案相矛盾）", screen.contains("diskCache?.clear"))
        assertTrue("内存中的解码结果仍需清理", screen.contains("memoryCache"))
        assertFalse("统计不应再靠 delay 猜测异步删完", maintenance.contains("delay(150)"))
        assertTrue("清日志必须走确认弹窗而不是点击即删", screen.contains("showClearLogsConfirm = true") && screen.contains("ClearLogsConfirmDialog("))
    }
}
