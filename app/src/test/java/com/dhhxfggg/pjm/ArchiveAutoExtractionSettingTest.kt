package com.dhhxfggg.pjm

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.db.AppDatabase
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.CabinetTasks
import com.dhhxfggg.pjm.domain.util.IngestionEngine
import com.dhhxfggg.pjm.domain.util.SettingKeys
import com.dhhxfggg.pjm.domain.util.SettingsManager
import kotlinx.coroutines.runBlocking
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZMethod
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

/**
 * 「自动解压」开关决定**压缩包本身是否入库**。
 *
 * ### 语义（容易搞错，必须钉住）
 *
 * | 设置 | 结果 |
 * |---|---|
 * | 开启自动解压 + 解压成功 | 压缩包**不入库**，只有解出的条目 |
 * | 开启自动解压 + 解压失败 | 报错且不入库（不把解不开的压缩包塞进「其他」） |
 * | 关闭自动解压 | 压缩包**原样进「其他」分类** |
 *
 * 第三行是用户的明确意图：「不自动解压」意味着「原样保存」，
 * 压缩包就该作为一个普通文件留在库里，而不是被丢掉。
 *
 * ### 为什么要专门测
 *
 * 这条语义只由设置决定，两种分支都要有测试守着；
 * 只测「开启」那一侧的话，把「关闭时也压进条目」改坏了不会有任何测试报警。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ArchiveAutoExtractionSettingTest {
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var tempRoot: File

    @Before
    fun setUp() {
        val base: Context = ApplicationProvider.getApplicationContext()
        tempRoot = Files.createTempDirectory("pjm-autoextract-").toFile()
        val files = File(tempRoot, "files").apply { mkdirs() }
        val cache = File(tempRoot, "cache").apply { mkdirs() }
        context =
            object : ContextWrapper(base) {
                override fun getFilesDir(): File = files

                override fun getCacheDir(): File = cache
            }
        CabinetTasks.resetForTest()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
    }

    @After
    fun tearDown() {
        setAutoExtraction(true)
        db.close()
        CabinetTasks.resetForTest()
        tempRoot.deleteRecursively()
    }

    /**
     * 写「自动解压」开关。
     *
     * 用 SettingsManager 实例（不是静态调用）：它的 store 是实例字段，
     * 而 DataStore 已按 Context 实例隔离 —— 这里用的就是这个测试自己的 Context，
     * 不会串到别的用例上。
     */
    private fun setAutoExtraction(enabled: Boolean) =
        runBlocking {
            SettingsManager(context).updateBooleanSetting(SettingKeys.ARCHIVE_AUTO_EXTRACTION, enabled)
        }

    private fun build7z(payloadSize: Int = 4096): Uri {
        val dir = File(context.cacheDir, "autoextract_" + System.nanoTime()).apply { mkdirs() }
        val archive = File(dir, "样本.7z")
        val payload = ByteArray(payloadSize) { 0x41 }
        SevenZOutputFile(archive).use { out ->
            out.setContentCompression(SevenZMethod.LZMA2)
            val entry =
                SevenZArchiveEntry().apply {
                    name = "payload.bin"
                    setSize(payload.size.toLong())
                }
            out.putArchiveEntry(entry)
            out.write(payload)
            out.closeArchiveEntry()
        }
        return Uri.fromFile(archive)
    }

    @Test
    fun autoExtractionOn_extractsAndKeepsArchiveOutOfLibrary() =
        runBlocking {
            setAutoExtraction(true)
            val uri = build7z()

            val summary = IngestionEngine.store(context = context, uris = listOf(uri), fileDao = db.fileDao())

            assertEquals("应该解出一个条目", 1, summary.imported)
            assertEquals("不该有失败", 0, summary.failed)
            assertTrue(
                "开启自动解压后压缩包本身不该入库（解出的条目才是用户要的）",
                db.fileDao().getFilesByCategoryOnce(CabinetManager.CAT_OTHERS).isEmpty(),
            )
        }

    @Test
    fun autoExtractionOff_keepsArchiveAsPlainFile() =
        runBlocking {
            setAutoExtraction(false)
            val uri = build7z()

            val summary = IngestionEngine.store(context = context, uris = listOf(uri), fileDao = db.fileDao())

            assertEquals("关闭自动解压时压缩包原样入库", 1, summary.imported)
            assertEquals("不该有失败", 0, summary.failed)
            val others = db.fileDao().getFilesByCategoryOnce(CabinetManager.CAT_OTHERS)
            assertEquals("压缩包应当进「其他」分类", 1, others.size)
            assertEquals("样本.7z", others.single().name)
        }
}
