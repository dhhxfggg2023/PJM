package com.dhhxfggg.pjm

import android.app.Application
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.util.SettingsManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

/**
 * 「恢复出厂设置」清空 SharedPreferences 的回归测试。
 *
 * 旧实现直接删 shared_prefs 下的 xml，但进程内已持有的 SharedPreferences 实例
 * 缓存了 mMap，不会因文件消失而重载 —— 用户恢复出厂后读到的仍是旧值，
 * 直到杀进程才生效。新实现按文件名逐个 edit().clear().commit()，
 * 同步清掉内存态与磁盘态。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SettingsResetTest {
    /** 阻塞式工作一律放后台线程（见下方说明） */
    private val background = Executors.newCachedThreadPool()
    private val tempDataStoreDirs = mutableListOf<File>()

    @After
    fun tearDown() {
        background.shutdownNow()
        tempDataStoreDirs.forEach { it.deleteRecursively() }
        tempDataStoreDirs.clear()
    }

    @Test
    fun resetAllSettings_clearsAlreadyHeldSharedPreferencesInstance() {
        val context: Context = ApplicationProvider.getApplicationContext()
        // DataStore 是进程级单例；被前一条用例的 shutdownNow() 打断的写会挂在
        // 同一条队列上，让本用例的 clear() 永远等不到回执（超时恰好卡满上限）。
        // 用独立文件名隔离，与 F8ViewModelTest 同一手法。
        val dir = Files.createTempDirectory("pjm-reset-test-datastore").toFile()
        tempDataStoreDirs += dir
        val independent: DataStore<Preferences> =
            PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + SupervisorJob())) {
                File(dir, "app_settings.preferences_pb")
            }
        val settingsManager = SettingsManager(context)
        settingsManager.useDataStoreForTest(independent)
        val prefs = context.getSharedPreferences("pjm_audio", Context.MODE_PRIVATE)
        prefs.edit().putString("stale_key", "stale_value").commit()
        val credentials = context.getSharedPreferences("ai_credential_store", Context.MODE_PRIVATE)
        credentials.edit().putString("api_key.test", "sealed-key").commit()
        val archivePasswords = context.getSharedPreferences("archive_password_store", Context.MODE_PRIVATE)
        archivePasswords.edit().putString("payloads", "sealed-passwords").commit()

        // 「恢复出厂设置」会写 DataStore（preferences.clear()），这一步必须放后台线程。
        //
        // 为什么：Robolectric 的主 Looper 默认 PAUSED，只有显式 idle() 才会推进。
        // 若在主线程上 runBlocking 等这次写入，主线程就被占住不再推进，
        // DataStore 的写等不到回执 —— 两者互等。实测表现为「这条用例单独跑通过、
        // 与别的测试类一起跑必挂死」。主线程只做 idle 与轮询。
        val failure = AtomicReference<Throwable?>()
        val done = AtomicReference<Boolean>()
        background.submit {
            // resetAllSettings 是挂起函数：后台线程里用 runBlocking 等它，
            // 阻塞的是后台线程而不是 Robolectric 的主线程。
            runCatching { runBlocking { settingsManager.resetAllSettings() } }
                .onFailure { failure.set(it) }
            done.set(true)
        }
        // 只 sleep，不 idle 主 Looper：idle 会让后台线程里的 DataStore 写等不到回执（互等死锁）。
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline && done.get() != true) {
            Thread.sleep(20)
        }
        assertNull("恢复出厂设置不应抛异常", failure.get())
        assertTrue("恢复出厂设置应在超时前完成", done.get() == true)

        // 关键：断言发生在【同一个实例】上 —— 删 xml 不会让它重载，
        // 只有 clear().commit() 才能让这里立刻读到清空后的值。
        assertNull(
            "恢复出厂后，已持有的 SP 实例必须立刻读到清空后的值",
            prefs.getString("stale_key", null),
        )
        assertEquals(
            "API Key 没有导出入口，恢复出厂设置绝不能顺手删掉",
            "sealed-key",
            credentials.getString("api_key.test", null),
        )
        assertNotNull(
            "解压密码同样不可恢复，必须保留",
            archivePasswords.getString("payloads", null),
        )
    }
}
