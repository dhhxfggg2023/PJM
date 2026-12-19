package com.dhhxfggg.pjm

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.domain.util.ShareUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 诊断日志导出的分享 Intent 结构回归测试。
 *
 * 真实设备上若 file_paths.xml 没声明 log_exports/，FileProvider.getUriForFile 会失败；
 * Robolectric 的临时目录与 Linux 系 FileProvider 根路径规则不一致，FileProvider 那一段无法在 JVM 单测里稳定复现，
 * 因此这里：
 * 1. 验证导出快照确实落在 FileProvider 暴露的 log_exports 目录下（路径层，与真机一致）；
 * 2. 用等价的内容 URI 验证多文件分享 Intent：ACTION_SEND_MULTIPLE、EXTRA_STREAM 带齐两份、ClipData 带齐两份；
 * 3. 验证只有一份日志时退回单文件 ACTION_SEND；不足/空列表返回 null。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LogExportShareTest {
    private val context: Application = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        PjmLogger.init(context)
        PjmLogger.clear()
        // Robolectric 的临时目录与 FileProvider 的根路径校验不兼容（真机无此问题），
        // 这里注册只回答 MIME 类型的桩 Provider，让 ClipData.newUri 能查询类型。
        // 必须先 attachInfo 设置 authority，否则 ContentProvider 校验 incoming authority 会拒绝。
        val authority = "com.dhhxfggg.pjm.testlogs"
        val provider =
            object : android.content.ContentProvider() {
                override fun onCreate(): Boolean = true

                override fun getType(uri: Uri): String = "text/plain"

                override fun query(
                    uri: Uri,
                    projection: Array<out String>?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                    sortOrder: String?,
                ): android.database.Cursor? = null

                override fun insert(
                    uri: Uri,
                    values: android.content.ContentValues?,
                ): Uri? = null

                override fun delete(
                    uri: Uri,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                ): Int = 0

                override fun update(
                    uri: Uri,
                    values: android.content.ContentValues?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                ): Int = 0
            }
        val info =
            android.content.pm.ProviderInfo().apply {
                this.authority = authority
                this.exported = false
            }
        provider.attachInfo(context, info)
        org.robolectric.shadows.ShadowContentResolver
            .registerProviderInternal(authority, provider)
    }

    private fun logUri(name: String): Uri = Uri.parse("content://com.dhhxfggg.pjm.testlogs/log_exports/$name")

    private fun seedLogs() {
        val logDir = File(context.filesDir, "logs").apply { mkdirs() }
        File(logDir, "pjm_business.log").writeText("business\n")
        File(logDir, "pjm_error.log").writeText("error-snapshot\n")
    }

    @Test
    fun exportedSnapshotsLandInExposedLogExportsDirectory() {
        seedLogs()
        val logs = PjmLogger.exportSnapshot(context)
        assertEquals("业务日志与错误日志必须一起导出", 2, logs.size)
        val expectedDir = File(context.cacheDir, "log_exports").absolutePath
        assertTrue("导出副本必须落在 file_paths.xml 暴露的 log_exports 目录", logs.all { it.parentFile?.absolutePath == expectedDir })
        assertTrue(logs.any { it.readText() == "error-snapshot\n" })
    }

    @Test
    fun multiFileShareIntentCarriesBothUrisInExtraStreamAndClipData() {
        val first = logUri("pjm_business-1.log")
        val second = logUri("pjm_error-1.log")
        val intent = ShareUtils.createShareChooserForUris(context, listOf(first, second), "share logs", "text/plain", multiple = true)
        assertNotNull(intent)
        assertEquals(Intent.ACTION_CHOOSER, intent!!.action)
        @Suppress("DEPRECATION")
        val inner = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        assertNotNull(inner)
        assertEquals(Intent.ACTION_SEND_MULTIPLE, inner!!.action)
        assertEquals("text/plain", inner.type)
        @Suppress("DEPRECATION")
        val streams = inner.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
        assertEquals("EXTRA_STREAM 必须带齐两份日志", listOf(first, second), streams)
        assertEquals("ClipData 也要带齐两份，部分 ROM 只按 ClipData 授予读权限", 2, inner.clipData?.itemCount)
        assertEquals(first, inner.clipData?.getItemAt(0)?.uri)
        assertEquals(second, inner.clipData?.getItemAt(1)?.uri)
        assertTrue("读权限标志必须同时挂在内层与 chooser 上", (inner.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0 && (intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
    }

    @Test
    fun singleLogFallsBackToSingleSendIntent() {
        val only = logUri("pjm_error-1.log")
        val intent = ShareUtils.createShareChooserForUris(context, listOf(only), "share logs", "text/plain", multiple = false)
        assertNotNull(intent)
        @Suppress("DEPRECATION")
        val inner = intent!!.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        assertEquals(Intent.ACTION_SEND, inner!!.action)
        @Suppress("DEPRECATION")
        assertEquals(only, inner.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
    }

    @Test
    fun emptyOrInsufficientListsReturnNull() {
        val only = logUri("only.log")
        assertNull(ShareUtils.createShareChooserForUris(context, emptyList(), "t", null, multiple = false))
        assertNull("multiple=true 但只有一个 URI 时不能构造 SEND_MULTIPLE", ShareUtils.createShareChooserForUris(context, listOf(only), "t", null, multiple = true))
        assertNull(ShareUtils.createShareChooserForFiles(context, emptyList(), "t", null, multiple = false))
        // 没有日志时快照应为空，不应凭空生成空文件
        val dir = File(context.filesDir, "logs").apply { mkdirs() }
        File(dir, "pjm_business.log").delete()
        File(dir, "pjm_error.log").delete()
        assertTrue(PjmLogger.exportSnapshot(context).isEmpty())
    }

    @Test
    fun exportFilesOutsideProviderRootsReturnNullInsteadOfPartialShare() {
        // 不在 FileProvider 暴露目录里的文件不能生成 URI，入口必须整体失败而不是静默少发一份
        val outside = File.createTempFile("pjm-outside-", ".log").apply { writeText("x") }
        try {
            assertNull(ShareUtils.createShareChooserForFiles(context, listOf(outside), "t", "text/plain", multiple = false))
        } finally {
            outside.delete()
        }
    }
}
