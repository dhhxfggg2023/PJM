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
 * 分卷压缩包的端到端入库。
 *
 * 两个回归点：
 * 1. **分卷要解开**，而不是把 `X.zip.001` 当成扩展名为 `001` 的普通文件塞进「其他」；
 * 2. **一个条目落库一个**：逐文件即时写库，并且落库那一刻就带着算好的内容指纹，
 *    不会出现「导入还没完、库里已经显示指纹对不上」的中间态。
 */
@RunWith(RobolectricTestRunner::class)
// 用普通 Application，不拉起真实的 MainApplication：
// 后者的 onCreate 会做磁盘 IO 并起后台协程（指纹预热、任务刷新），
// 它们与用例自己写的库文件共享 `filesDir`，全量跑时会把「能导的照导」这条断言翻成随机失败。
@Config(sdk = [34], application = Application::class)
class SplitArchiveImportTest {
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var tempRoot: File

    @Before
    fun setUp() {
        val base: Context = ApplicationProvider.getApplicationContext()
        // 资源柜写在 filesDir 下，而 Robolectric 全量跑时 Application 目录可能被别的用例
        // 或后台任务碰到。给这个类一个独立的临时根目录，避免「能导的照导」随机变 1 条。
        tempRoot = Files.createTempDirectory("pjm-split-import-").toFile()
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
        db.close()
        CabinetTasks.resetForTest()
        tempRoot.deleteRecursively()
    }

    private fun buildZip(entries: Map<String, String>): ByteArray {
        val f = File(context.cacheDir, "split_src_" + System.nanoTime() + ".zip")
        ZipOutputStream(f.outputStream()).use { zos ->
            for ((name, text) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(text.toByteArray())
                zos.closeEntry()
            }
        }
        return f.readBytes()
    }

    private fun writeVolumes(
        baseName: String,
        bytes: ByteArray,
        parts: Int,
    ): List<Uri> {
        val dir = File(context.cacheDir, "vol_" + System.nanoTime()).apply { mkdirs() }
        val chunk = (bytes.size + parts - 1) / parts
        return (0 until parts).map { i ->
            val from = i * chunk
            val to = minOf(bytes.size, from + chunk)
            val file = File(dir, "$baseName.%03d".format(i + 1))
            file.writeBytes(bytes.copyOfRange(from, to))
            Uri.fromFile(file)
        }
    }

    @Test
    fun splitZip_volumesAreJoinedAndExtracted() =
        runBlocking {
            val zip = buildZip(mapOf("说明.txt" to "AAA", "清单.txt" to "BBBB"))
            val uris = writeVolumes("演示包.zip", zip, parts = 2)

            val summary = IngestionEngine.store(context = context, uris = uris, fileDao = db.fileDao())

            assertEquals("两卷应该解出两个条目", 2, summary.imported)
            assertEquals("不该有失败", 0, summary.failed)
            assertEquals("不该有跳过", 0, summary.skipped)

            val texts = db.fileDao().getFilesByCategoryOnce(CabinetManager.CAT_TEXTS)
            assertEquals("解出的条目都该在库里", 2, texts.size)
            assertTrue(
                "落库那一刻就该带内容指纹：否则完整性校验会把刚导入的文件报成「未参与校验」",
                texts.all { it.contentHash != null },
            )
            // 分卷本身不入库：它只是解压的输入，不是用户要的资产
            val others = db.fileDao().getFilesByCategoryOnce(CabinetManager.CAT_OTHERS)
            assertTrue("分卷的下标文件不该出现在库里: " + others.map { it.name }, others.isEmpty())
        }

    @Test
    fun singleVolumeWithoutSiblings_isStoredAsPlainFile() =
        runBlocking {
            val zip = buildZip(mapOf("说明.txt" to "AAA"))
            val uris = writeVolumes("缺卷包.zip", zip, parts = 3).take(1)

            val summary = IngestionEngine.store(context = context, uris = uris, fileDao = db.fileDao())

            assertEquals("缺卷时拼不出压缩包：原样入库，不能丢", 1, summary.imported)
            // 解压产物一个都没有：压缩包没被解开，里面的「说明.txt」不该出现
            assertTrue(db.fileDao().getFilesByCategoryOnce(CabinetManager.CAT_TEXTS).isEmpty())
            val all = db.fileDao().getFilesByCategoryOnce(CabinetManager.CAT_OTHERS)
            assertEquals("这一卷要原样留着", 1, all.size)
            assertEquals(
                "按原始字节入库（大小必须与这一卷一致）",
                File(uris.single().path!!).length(),
                all.single().size,
            )
        }

    @Test
    fun oneUnreadableUriDoesNotBlockTheOthers() =
        runBlocking {
            val dir = File(context.cacheDir, "plain_" + System.nanoTime()).apply { mkdirs() }
            val first = File(dir, "第一份.txt").apply { writeText("AAA") }
            val second = File(dir, "第二份.txt").apply { writeText("BBB") }
            val broken = Uri.parse("content://no.such.provider/missing.bin")

            val summary =
                IngestionEngine.store(
                    context = context,
                    uris = listOf(Uri.fromFile(first), Uri.fromFile(second), broken),
                    fileDao = db.fileDao(),
                )

            assertEquals(
                "能导的必须照导（一个失败不拖累其余） summary=$summary " +
                    "db=" + db.fileDao().getFilesByCategoryOnce(CabinetManager.CAT_TEXTS).map { it.name },
                2,
                summary.imported,
            )
            assertEquals("打不开的那一个计一次失败", 1, summary.failed)
            assertEquals(2, db.fileDao().getFilesByCategoryOnce(CabinetManager.CAT_TEXTS).size)
        }
}
