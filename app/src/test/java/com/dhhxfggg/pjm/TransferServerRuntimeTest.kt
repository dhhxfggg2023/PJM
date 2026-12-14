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
}
