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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 自动解压开启时，压缩包解压失败不得静默按原文件入库，必须报错计数。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ArchiveFailureNoFallbackTest {
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var tempRoot: File

    @Before
    fun setUp() {
        val base: Context = ApplicationProvider.getApplicationContext()
        tempRoot = Files.createTempDirectory("pjm-archive-fail-").toFile()
        val files = File(tempRoot, "files").apply { mkdirs() }
        val cache = File(tempRoot, "cache").apply { mkdirs() }
        context =
            object : ContextWrapper(base) {
                override fun getFilesDir(): File = files

                override fun getCacheDir(): File = cache
            }
        CabinetTasks.resetForTest()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        runBlocking {
            SettingsManager(context).updateBooleanSetting(SettingKeys.ARCHIVE_AUTO_EXTRACTION, true)
        }
    }

    @After
    fun tearDown() {
        runCatching {
            kotlinx.coroutines.runBlocking {
                SettingsManager(context).updateBooleanSetting(SettingKeys.ARCHIVE_AUTO_EXTRACTION, true)
            }
        }
        db.close()
        CabinetTasks.resetForTest()
        tempRoot.deleteRecursively()
    }

    @Test
    fun truncatedZipIsRejectedInsteadOfStoredAsPlainFile() =
        runBlocking {
            val src = File(context.cacheDir, "good.zip")
            ZipOutputStream(src.outputStream()).use { zos ->
                zos.putNextEntry(ZipEntry("payload.txt"))
                zos.write("hello world, enough bytes".toByteArray())
                zos.closeEntry()
            }
            val broken = File(context.cacheDir, "broken.zip")
            broken.writeBytes(src.readBytes().copyOf(src.length().toInt() / 2))

            val summary = IngestionEngine.store(context = context, uris = listOf(Uri.fromFile(broken)), fileDao = db.fileDao())

            assertEquals("损坏压缩包必须计一次失败", 1, summary.failed)
            assertEquals("失败时不得入库任何文件", 0, summary.imported)
            assertTrue("不得把原压缩包塞进「其他」", db.fileDao().getFilesByCategoryOnce(CabinetManager.CAT_OTHERS).isEmpty())
            assertTrue(
                "整库都不得有任何入库行",
                db
                    .fileDao()
                    .getAllFiles()
                    .first()
                    .isEmpty(),
            )
            assertTrue("失败时不得列入可删除原件", summary.deletableUris.isEmpty())
        }
}
