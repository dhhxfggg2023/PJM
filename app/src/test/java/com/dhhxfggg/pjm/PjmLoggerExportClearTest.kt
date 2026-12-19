package com.dhhxfggg.pjm

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.util.PjmLogger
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
 * 诊断日志清理与导出的回归测试。
 *
 * 修复前的三个问题：
 * 1. 导出只分享业务日志，错误日志（E 级堆栈与崩溃上下文）从未被带出；
 * 2. clear() 不报告真实结果，删失败也弹「日志已清除」；
 * 3. 清日志无确认，误触会丢掉当次问题现场。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PjmLoggerExportClearTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val logDir: File get() = File(context.filesDir, "logs")
    private val exportDir: File get() = File(context.cacheDir, "log_exports")

    @Before
    fun setUp() {
        PjmLogger.init(context)
        PjmLogger.clear()
        exportDir.deleteRecursively()
    }

    /** 直接写夹具文件（不经过 PjmLogger，避免后台 writer 线程并发追加干扰字节数断言） */
    private fun ensureBothLogs() {
        logDir.mkdirs()
        File(logDir, "pjm_business.log").writeText("business-line\n")
        File(logDir, "pjm_error.log").writeText("error-line\n")
    }

    @Test
    fun exportSnapshotIncludesBothBusinessAndErrorLogs() {
        ensureBothLogs()
        val exported = PjmLogger.exportSnapshot(context, now = 1_800_000_000_000L)
        assertEquals("业务日志与错误日志都必须导出，不能只剩 business", 2, exported.size)
        val names = exported.map { it.name }
        assertTrue(names.any { it.startsWith("pjm_business-") && it.endsWith(".log") })
        assertTrue(names.any { it.startsWith("pjm_error-") && it.endsWith(".log") })
        assertTrue("导出必须落到 FileProvider 暴露的 log_exports 目录", exported.all { it.parentFile?.absolutePath == exportDir.absolutePath })
        assertEquals("business-line\n", exported.first { it.name.startsWith("pjm_business") }.readText())
        assertEquals("error-line\n", exported.first { it.name.startsWith("pjm_error") }.readText())
    }

    @Test
    fun exportSnapshotSkipsMissingOrEmptyLogs() {
        logDir.mkdirs()
        File(logDir, "pjm_business.log").writeText("")
        File(logDir, "pjm_error.log").writeText("only-error\n")
        val exported = PjmLogger.exportSnapshot(context, now = 1_800_000_000_001L)
        assertEquals("只有错误日志存在时也要能导出", 1, exported.size)
        assertEquals("only-error\n", exported.single().readText())
    }

    @Test
    fun repeatedExportsInSameMillisecondDoNotOverwriteEachOther() {
        ensureBothLogs()
        val first = PjmLogger.exportSnapshot(context, now = 1_800_000_000_000L)
        val second = PjmLogger.exportSnapshot(context, now = 1_800_000_000_000L)
        assertEquals(2, first.size)
        assertEquals(2, second.size)
        assertTrue("两次导出不能落在同一文件", first.map { it.absolutePath }.intersect(second.map { it.absolutePath }.toSet()).isEmpty())
    }

    @Test
    fun clearRemovesBusinessErrorRolledBackupsAndExportDirAndReportsFreedBytes() {
        ensureBothLogs()
        File(logDir, "pjm_business.log.old").writeText("rolledback\n")
        File(logDir, "pjm_error.log.old").writeText("rollederror\n")
        PjmLogger.exportSnapshot(context, now = 1_800_000_000_000L)

        fun dirBytes(dir: File): Long = dir.listFiles()?.sumOf { if (it.isFile) it.length() else dirBytes(it) } ?: 0L
        // 期望释放量 = logs 目录（业务/错误/滚动备份）+ cacheDir/log_exports 快照
        val before = dirBytes(logDir) + dirBytes(exportDir)
        assertTrue(before > 0)

        val result = PjmLogger.clear()

        assertEquals("应如实报告释放的字节数", before, result.freedBytes)
        assertTrue("全部删成功不应有失败项", result.failedNames.isEmpty())
        assertFalse(File(logDir, "pjm_business.log").exists())
        assertFalse(File(logDir, "pjm_error.log").exists())
        assertFalse(File(logDir, "pjm_business.log.old").exists())
        assertFalse(File(logDir, "pjm_error.log.old").exists())
        assertFalse("导出目录也应一起清掉，避免占用不清零", exportDir.exists())
    }

    @Test
    fun clearOnEmptyDirReportsZeroAndNoFailures() {
        ensureBothLogs().also {
            File(logDir, "pjm_business.log").delete()
            File(logDir, "pjm_error.log").delete()
        }
        val result = PjmLogger.clear()
        assertEquals(0L, result.freedBytes)
        assertTrue(result.failedNames.isEmpty())
    }

    @Test
    fun clearDoesNotReportRolledBackupsAsFailuresAfterBeingDeletedViaDirectoryScan() {
        // 回归：旧实现先把 businessLogFile 删一遍，再遍历目录里的 *.old；targets 若不去重，
        // 同一文件会被处理两次，第二次 deleteRecursively() 返回 false 被误记为删除失败。
        ensureBothLogs()
        File(logDir, "pjm_business.log.old").writeText("old\n")
        val result = PjmLogger.clear()
        assertTrue("不能把已经删掉的文件误报为失败：${'$'}{result.failedNames}", result.failedNames.isEmpty())
    }

    @Test
    fun exportFunctionWiringUsesSnapshotAndSharesBothFiles() {
        val share = File("src/main/java/com/dhhxfggg/pjm/domain/util/ShareUtils.kt").readText(Charsets.UTF_8)
        val dialogs = File("src/main/java/com/dhhxfggg/pjm/ui/screen/SettingsDialogs.kt").readText(Charsets.UTF_8)
        val hosts = File("src/main/java/com/dhhxfggg/pjm/ui/screen/SettingsDialogHosts.kt").readText(Charsets.UTF_8)
        val paths = File("src/main/res/xml/file_paths.xml").readText(Charsets.UTF_8)
        assertTrue("file_paths.xml 必须暴露 log_exports，否则 FileProvider 无法生成分享 URI", paths.contains("path=\"log_exports/\""))
        assertTrue("导出必须走快照（同时含错误日志）", dialogs.contains("PjmLogger") && dialogs.contains("exportSnapshot(context)"))
        assertTrue("导出不得再只分享 business 原文件", !dialogs.contains("PjmLogger.getLogFile()?.let") && !dialogs.contains("createShareChooser(context, logFile,"))
        assertTrue("多文件分享入口存在", share.contains("fun createShareChooserForFiles("))
        assertTrue("清日志必须读 clear() 的真实结果", hosts.contains("PjmLogger.clear()") && hosts.contains("result.failedNames.isNotEmpty()"))
        assertTrue("清日志失败时必须提示失败而不是成功", hosts.contains("status_logs_clear_failed"))
    }
}
