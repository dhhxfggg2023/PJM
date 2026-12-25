package com.dhhxfggg.pjm

import android.app.Application
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.db.AppDatabase
import com.dhhxfggg.pjm.domain.util.IngestionEngine
import com.dhhxfggg.pjm.domain.util.SevenZipUtils
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZMethod
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File

/**
 * content:// 分享进来的 7z 压缩包必须被识别为 7z 并真正解出条目。
 *
 * 回归点：物化到私有目录后的临时名是 `ext_idx_<数字>.tmp_`，没有扩展名；
 * 旧实现把 temp 包成 file:// 丢回 extractArchive，按 .tmp_ 猜格式落到 ZIP 通道，
 * 7z 字节被当 ZIP 打开必失败 —— 用户导入后界面只看到「任务全部完成」，实际一个文件都没进库。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ContentUriArchiveFormatTest {
    private fun build7z(
        name: String,
        entryName: String,
        body: ByteArray,
    ): File {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val file = File(ctx.cacheDir, name)
        SevenZOutputFile(file).use { out ->
            out.setContentCompression(SevenZMethod.LZMA2)
            val e =
                SevenZArchiveEntry().apply {
                    this.name = entryName
                    setSize(body.size.toLong())
                }
            out.putArchiveEntry(e)
            out.write(body)
            out.closeArchiveEntry()
        }
        return file
    }

    private fun contentUriFor(
        bytes: ByteArray,
        name: String,
    ): Uri {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val uri = Uri.parse("content://pjm.test/$name")
        // 每次 openInputStream 都返回新流：真实 provider 也是每次打开都从头读，
        // 注册同一个 ByteArrayInputStream 会在第二次打开时读到空流（预检读魔数后再物化就失败）。
        shadowOf(ctx.contentResolver).registerInputStreamSupplier(uri) { ByteArrayInputStream(bytes) as java.io.InputStream }
        return uri
    }

    @Test
    fun sevenZipFromContentUri_extractsEntriesInsteadOfFailingAsZip() =
        runBlocking {
            val ctx = ApplicationProvider.getApplicationContext<Application>()
            val body = "hello from 7z".toByteArray()
            val src = build7z("share_src.7z", "payload.txt", body)
            val uri = contentUriFor(src.readBytes(), "桃良阿宅 7z.7z")
            val extracted = mutableMapOf<String, String>()
            val outcome =
                SevenZipUtils.extractArchive(ctx, uri) { name, input ->
                    extracted[name] = input.readBytes().toString(Charsets.UTF_8)
                }
            assertEquals("content:// 的 7z 必须真正解出条目", SevenZipUtils.ExtractOutcome.EXTRACTED, outcome)
            assertEquals("hello from 7z", extracted["payload.txt"])
        }

    @Test
    fun ingestSevenZipFromContentUri_importsEntriesAndReportsNoFailure() =
        runBlocking {
            val ctx = ApplicationProvider.getApplicationContext<Application>()
            val body = ByteArray(4096) { (it % 251).toByte() }
            val src = build7z("share_ingest_src.7z", "photo.jpg", body)
            val uri = contentUriFor(src.readBytes(), "share_ingest.7z")
            val db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).build()
            try {
                val summary = IngestionEngine.store(context = ctx, uris = listOf(uri), fileDao = db.fileDao())
                assertTrue("解压出的条目必须入库：imported=" + summary.imported, summary.imported >= 1)
                assertEquals("不应计失败", 0, summary.failed)
                val stored = db.fileDao().getAllFiles().first()
                assertTrue("库里必须有解出的 jpg", stored.any { it.name == "photo.jpg" })
                assertTrue("不得把原 7z 当普通文件兜底入库", stored.none { it.name.endsWith(".7z") })
            } finally {
                db.close()
            }
        }

    @Test
    fun ingestCompletionBannerMarksErrorAndProgressOneWhenArchiveFails() =
        runBlocking {
            val ctx = ApplicationProvider.getApplicationContext<Application>()
            com.dhhxfggg.pjm.domain.util.CabinetTasks
                .resetForTest()
            val db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).build()
            try {
                val good = build7z("banner_good.7z", "a.txt", "hello".toByteArray()).readBytes()
                // 截断 7z：魔数在头部，解压必 FAILED
                val broken = good.copyOf(good.size / 2)
                val badUri = contentUriFor(broken, "bad_banner.7z")
                val summary = IngestionEngine.store(context = ctx, uris = listOf(badUri), fileDao = db.fileDao())
                assertEquals(1, summary.failed)
                val task =
                    com.dhhxfggg.pjm.domain.util.CabinetManager.activeTasks.value
                        .firstOrNull { it.taskId == com.dhhxfggg.pjm.domain.util.CabinetTasks.TASK_STORE }
                assertTrue("收尾必须更新顶部任务卡（TakeoverScanEngine 等默认空回调路径同样生效）", task != null)
                assertTrue("失败横幅必须 isError=true 才能触发自动清理", task!!.isError)
                assertEquals(1f, task.progress, 0.001f)
                assertFalse("失败横幅绝不能写『任务全部完成』", task.message.contains(ctx.getString(R.string.status_all_tasks_complete)))
            } finally {
                db.close()
                com.dhhxfggg.pjm.domain.util.CabinetTasks
                    .resetForTest()
            }
        }
}
