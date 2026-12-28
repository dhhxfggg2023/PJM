package com.dhhxfggg.pjm

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.CabinetTasks
import com.dhhxfggg.pjm.domain.util.IngestionStatus
import com.dhhxfggg.pjm.domain.util.TakeoverImportTaskId
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 接管后台导入与手动导入的进度与取消标志隔离，以及等密码横幅不算活跃运行。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TakeoverProgressIsolationTest {
    @Before
    fun setUp() {
        CabinetTasks.resetForTest()
    }

    @After
    fun tearDown() {
        CabinetTasks.resetForTest()
    }

    @Test
    fun takeoverTaskIdIsIsolatedFromManualStore() {
        assertEquals("接管导入必须使用独立进度 id", "takeover_import", TakeoverImportTaskId.ID)
        CabinetManager.updateProgress(0.4f, "手动导入", taskId = CabinetTasks.TASK_STORE)
        CabinetManager.updateProgress(0.2f, "接管导入", taskId = TakeoverImportTaskId.ID)
        val tasks = CabinetTasks.activeTasks.value
        assertEquals(2, tasks.size)
        assertEquals(0.4f, tasks.first { it.taskId == CabinetTasks.TASK_STORE }.progress)
        assertEquals(0.2f, tasks.first { it.taskId == TakeoverImportTaskId.ID }.progress)
        CabinetManager.requestCancelTask(CabinetTasks.TASK_STORE)
        assertTrue(CabinetManager.isTaskCancelled(CabinetTasks.TASK_STORE))
        assertFalse("取消手动导入不得串扰接管导入的取消标志", CabinetManager.isTaskCancelled(TakeoverImportTaskId.ID))
    }

    @Test
    fun waitingForPasswordBannerDoesNotCountAsActiveOperation() {
        IngestionStatus.reportFinal(
            context = ApplicationProvider.getApplicationContext<Application>(),
            imported = 0,
            failed = 0,
            onStatus = {},
            onProgress = {},
            passwordRequired = 1,
            taskId = TakeoverImportTaskId.ID,
        )
        val banner = CabinetTasks.activeTasks.value.firstOrNull { it.taskId == TakeoverImportTaskId.ID }
        assertEquals("等密码横幅应保留", true, banner != null)
        assertFalse("等密码横幅不得算作运行中，否则屏幕常亮与后台让位卡死", banner!!.isActive)
        assertFalse(CabinetTasks.activeTasks.value.any { it.isActive })
    }
}
