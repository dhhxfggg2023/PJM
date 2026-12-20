package com.dhhxfggg.pjm

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.db.AppDatabase
import com.dhhxfggg.pjm.domain.transfer.TransferServerRuntime
import kotlinx.coroutines.runBlocking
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

/** 传输服务运行时：AI 与设置页共用同一个开关，启动/停止后的状态必须一致。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TransferServerRuntimeTest {
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var runtime: TransferServerRuntime

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        runtime = TransferServerRuntime(context, db.fileDao())
    }

    @After
    fun tearDown() =
        runBlocking {
            // 失败路径也保证端口被释放，避免后续测试被 8787 占用拖累
            runtime.setEnabled(false)
            db.close()
        }

    @Test
    fun startAndStopUpdatesTheSameState() =
        runBlocking {
            assertNull("启动不应报错", runtime.setEnabled(true))
            assertTrue("启动后 state.running 必须为 true", runtime.state.value.running)
            assertFalse("启动中标记必须回收", runtime.state.value.starting)
            assertEquals(8787, runtime.state.value.port)

            assertNull("停止不应报错", runtime.setEnabled(false))
            assertFalse("停止后 state.running 必须为 false", runtime.state.value.running)
            assertEquals(0, runtime.state.value.port)
        }

    @Test
    fun activityIsReferenceCountedSoOneFinishingTransferCannotUnlockStop() =
        runBlocking {
            assertNull(runtime.setEnabled(true))
            // 推送与取回各持一份：先结束的一方释放后，另一方仍在传输，不能允许停服
            runtime.markActivity(true)
            runtime.markActivity(true)
            runtime.markActivity(false)
            val blocked = runtime.setEnabled(false)
            assertTrue("还有一份传输活动时停服必须被拒绝", blocked != null)
            assertTrue("被拒绝后服务必须仍在运行", runtime.state.value.running)
            // 误多释放一次不能把计数减成负数导致永远放行
            runtime.markActivity(false)
            runtime.markActivity(false)
            runtime.markActivity(true)
            val stillBlocked = runtime.setEnabled(false)
            assertTrue("计数不能为负：仍有一份活动时停服必须被拒绝", stillBlocked != null)
            runtime.markActivity(false)
            assertNull("全部释放后允许停服", runtime.setEnabled(false))
            assertFalse(runtime.state.value.running)
        }
}
