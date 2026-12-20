package com.dhhxfggg.pjm

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.util.UpdateChecker
import com.dhhxfggg.pjm.domain.util.UpdateController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class UpdateControllerCancelTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext<Context>().applicationContext
        UpdateController.resetForTest()
    }

    @After
    fun tearDown() {
        UpdateController.resetForTest()
    }

    private fun publishUpdate() {
        UpdateController.publishAvailable(
            UpdateChecker.CheckResult.UpdateAvailable(
                latestVersion = "9.9.9",
                currentVersion = "0.0.1",
                releaseNotes = "",
                releaseUrl = "https://github.com/x/y/releases/latest",
                apkUrl = "https://github.com/x/y/releases/download/v9.9.9/a.apk",
                apkSizeBytes = 1234L,
            ),
        )
    }

    @Test
    fun cancelDownloadClearsProgressAndDoesNotLeaveDownloadingState() {
        publishUpdate()
        val started = CompletableDeferred<Unit>()
        UpdateController.downloadForTest = { _, _, onProgress ->
            onProgress(0.25f)
            started.complete(Unit)
            // 永远挂起，直到被取消；测试只验证状态回滚，不碰真实网络。
            delay(60_000)
            throw CancellationException("cancelled")
        }
        UpdateController.startDownload(context)
        assertTrue("下载开始后应有进度", waitUntil { UpdateController.downloadProgress.value != null })
        assertTrue("应进入下载状态", UpdateController.isDownloading())
        Thread.sleep(100)
        UpdateController.cancelDownload()
        assertTrue("取消后进度必须清空", waitUntil { UpdateController.downloadProgress.value == null })
        assertTrue("取消后不应再标记为下载中", waitUntil { !UpdateController.isDownloading() })
        // 取消不是失败：不能写失败提示，也不能把待更新横幅关掉。
        assertNull(UpdateController.message.value)
        assertFalse(UpdateController.dismissed.value)
        assertEquals("9.9.9", UpdateController.available.value?.latestVersion)
    }

    @Test
    fun cancelWithoutDownloadIsNoOp() {
        publishUpdate()
        UpdateController.cancelDownload()
        assertNull(UpdateController.downloadProgress.value)
        assertFalse(UpdateController.isDownloading())
        assertNull(UpdateController.message.value)
    }

    @Test
    fun userDismissalPersistsAcrossProcessRestart() {
        publishUpdate()
        UpdateController.dismissByUser(context)
        assertNull("手动关闭后横幅立即消失", UpdateController.available.value)
        // 模拟进程重启：清掉全部内存态，持久化的关闭记录必须仍在
        UpdateController.resetForTest()
        val prefs = context.getSharedPreferences("pjm_update", Context.MODE_PRIVATE)
        assertEquals("手动关闭的版本必须持久化", "9.9.9", prefs.getString("dismissed_tag", null))
        // 重新发布同一版本仍然会被记住关闭（checkOnce 里比对的是持久值）；不同版本不受影响
        assertTrue(prefs.getString("dismissed_tag", null) != "9.9.10")
    }

    @Test
    fun autoHideDoesNotPersistDismissal() {
        publishUpdate()
        UpdateController.dismiss()
        val prefs = context.getSharedPreferences("pjm_update", Context.MODE_PRIVATE)
        assertNull("8 秒自动淡出不落盘，下次冷启动仍应提醒这一版", prefs.getString("dismissed_tag", null))
    }

    private fun waitUntil(predicate: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return true
            Thread.sleep(20)
        }
        return predicate()
    }
}
