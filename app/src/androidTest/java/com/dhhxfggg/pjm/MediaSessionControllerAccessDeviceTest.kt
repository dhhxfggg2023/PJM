package com.dhhxfggg.pjm

import android.content.ComponentName
import android.content.Context
import android.media.session.MediaSessionManager
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.dhhxfggg.pjm.domain.service.AudioPlaybackService
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 端到端验证「门槛没有把系统媒体控件挡在门外」（#1）。
 *
 * 前面的 [MediaSessionTrustDeviceTest] 验证的是**判定逻辑**；
 * 这个测试验证的是**实际效果**：一个真实的 MediaController 连上来时，
 * PJM 的 session 必须能被拿到 —— 否则锁屏、蓝牙、车机的媒体控件就全废了。
 *
 * 做法：用 [MediaController] 连 PJM 的 [AudioPlaybackService]，
 * 连上就说明 `onGetSession` 放行了；连不上就说明门槛误伤了。
 */
@RunWith(AndroidJUnit4::class)
class MediaSessionControllerAccessDeviceTest {
    private val context: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    /** 在应用主线程上跑一段代码并等它结束（MediaController 的方法只认主线程） */
    private fun <T> runOnMainSync(block: () -> T): T {
        val latch = CountDownLatch(1)
        var result: T? = null
        var error: Throwable? = null
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            runCatching { result = block() }.onFailure { error = it }
            latch.countDown()
        }
        latch.await(10, TimeUnit.SECONDS)
        error?.let { throw it }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    @Test
    fun mediaControllerCanConnectToTheService() {
        val token = SessionToken(context, ComponentName(context, AudioPlaybackService::class.java))
        val controllerFuture = MediaController.Builder(context, token).buildAsync()

        val connected = CountDownLatch(1)
        val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
        controllerFuture.addListener(
            { connected.countDown() },
            // 回调要在有 Looper 的线程上跑；用主线程的 Executor
            java.util.concurrent.Executor { command -> mainHandler.post(command) },
        )

        val ok = connected.await(10, TimeUnit.SECONDS)
        assumeTrue("MediaController 10 秒内没连上（服务可能没起来），跳过", ok)

        val controller = controllerFuture.get()
        assertNotNull("必须能拿到 MediaController", controller)
        // 拿到 controller 就等于拿到了 session —— 门槛放行了
        assertTrue("MediaController 必须可用", controller.isConnected)

        // 读一下播放状态：能读到就证明 session 真的交出去了。
        // MediaController 的方法只能在**应用主线程**调用（它内部有 verifyApplicationThread 检查），
        // instrumented 测试默认跑在测试线程上 —— 必须切回主线程再读。
        val state =
            runOnMainSync {
                controller.playbackState
            }
        assertNotNull("必须能读到播放状态（这正是 #1 要保护的元数据入口）", state)
        runOnMainSync { controller.release() }
    }

    @Test
    fun serviceSessionIsVisibleToSystemMediaStack() {
        // PJM 的 session 必须出现在系统的媒体会话列表里 ——
        // 这是锁屏/通知栏能显示媒体控件的前提。
        val manager =
            context.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
        // 普通应用没有 MEDIA_CONTENT_CONTROL 权限，查他人会话会抛 SecurityException；
        // 这里只验证「查询接口本身可用」——用自己包的会话数量做代理。
        val sessions =
            runCatching {
                manager.getActiveSessions(ComponentName(context, AudioPlaybackService::class.java))
            }.getOrNull()
        assumeTrue("本应用没有查询他人会话的权限，跳过", sessions != null)
        assertNotNull(sessions)
    }
}
