package com.dhhxfggg.pjm

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.ai.backup.AiPackageIo
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 导出改为「缓存文件 + 系统分享」后的落盘约定。
 *
 * ### 防的是什么
 * FileProvider 只暴露 file_paths.xml 里声明过的目录。导出文件若写进
 * 别的缓存子目录，分享时 getUriForFile 会抛 IllegalArgumentException，
 * 表现是「点了导出没反应」；单元测试里 BuildConfig 路径对不上时也可能
 * 看起来一切正常。所以这里钉住目录与文件名，并确认内容按 UTF-8 写成。
 *
 * 真正的分享面板无法在 Robolectric 里驱动，这里只验证交给分享的文件存在、可读。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AiExportShareTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val exportDir: File get() = File(context.cacheDir, "ai_exports")

    @Before
    fun setUp() {
        exportDir.deleteRecursively()
    }

    @After
    fun tearDown() {
        exportDir.deleteRecursively()
    }

    @Test
    fun exportWritesUtf8FileIntoExposedCacheDir() =
        runBlocking {
            val name = AiPackageIo.exportName("pjm-memory")
            assertTrue("文件名要带前缀", name.startsWith("pjm-memory-"))
            assertTrue("文件名要是 json", name.endsWith(".json"))

            val body = """{"text":"记住：我喜欢西红柿"}"""
            val file = AiPackageIo.writeExportFile(context, name, body).getOrThrow()

            assertTrue("导出文件必须存在", file.isFile)
            assertEquals("必须落在 file_paths.xml 暴露的 ai_exports/ 下", exportDir.absolutePath, file.parentFile?.absolutePath)
            assertEquals("内容必须原样按 UTF-8 写回", body, file.readText(Charsets.UTF_8))
        }

    @Test
    fun exportCleansFilesOlderThanOneDay() =
        runBlocking {
            exportDir.mkdirs()
            val stale = File(exportDir, "stale.json").apply { writeText("old") }
            stale.setLastModified(System.currentTimeMillis() - 25L * 60 * 60 * 1000)

            AiPackageIo.writeExportFile(context, AiPackageIo.exportName("pjm-knowledge"), "{}").getOrThrow()

            assertFalse("超过 24 小时的旧导出应被清掉", stale.exists())
        }
}
