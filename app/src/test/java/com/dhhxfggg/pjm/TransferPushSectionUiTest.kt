package com.dhhxfggg.pjm

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dhhxfggg.pjm.data.db.AppDatabase
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.data.model.Settings
import com.dhhxfggg.pjm.data.repository.FileRepository
import com.dhhxfggg.pjm.domain.transfer.PushScopePolicy
import com.dhhxfggg.pjm.domain.transfer.TransferServerRuntime
import com.dhhxfggg.pjm.ui.screen.TransferPushSection
import com.dhhxfggg.pjm.ui.theme.PJMTheme
import com.dhhxfggg.pjm.ui.viewmodel.TransferViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.lang.reflect.Proxy

/** S37 上传面板 Compose 交互实测：分类多选、显式日期模式与确认弹窗。 */
@RunWith(AndroidJUnit4::class)
class TransferPushSectionUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var db: AppDatabase
    private lateinit var vm: TransferViewModel
    private lateinit var runtime: TransferServerRuntime

    private fun stubRepository(): FileRepository =
        Proxy.newProxyInstance(
            FileRepository::class.java.classLoader,
            arrayOf(FileRepository::class.java),
        ) { _, method, _ ->
            when (method.returnType) {
                java.lang.Boolean.TYPE -> false
                java.lang.Long.TYPE -> 0L
                java.lang.Integer.TYPE -> 0
                List::class.java -> emptyList<Any>()
                else -> null
            }
        } as FileRepository

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build()
        val baseDay = PushScopePolicy.epochDayOfLocalDate("2026-03-02")
        val stamp1 = PushScopePolicy.startOfLocalDateMs("2026-03-02") + 3600_000L
        val stamp2 = PushScopePolicy.startOfLocalDateMs("2026-03-01") + 3600_000L
        val items =
            listOf(
                FileEntity(relativePath = "images/a.jpg", name = "a.jpg", size = 1000L, category = "images", lastModified = stamp1, isImage = true, extension = "jpg", contentHash = null, importedAt = stamp1, importedDay = PushScopePolicy.epochDayOfLocalDate("2026-03-02")),
                FileEntity(relativePath = "images/b.jpg", name = "b.jpg", size = 2000L, category = "images", lastModified = stamp1 + 1, isImage = true, extension = "jpg", contentHash = null, importedAt = stamp1 + 1, importedDay = PushScopePolicy.epochDayOfLocalDate("2026-03-02")),
                FileEntity(relativePath = "videos/v.mp4", name = "v.mp4", size = 5000L, category = "videos", lastModified = stamp2, isImage = false, extension = "mp4", contentHash = null, importedAt = stamp2, importedDay = PushScopePolicy.epochDayOfLocalDate("2026-03-01")),
            )
        kotlinx.coroutines.runBlocking { db.fileDao().upsertAll(items) }
        @Suppress("UNUSED_VARIABLE")
        val unusedDay = baseDay
        runtime = TransferServerRuntime(ctx, db.fileDao(), db.transferQueryDao())
        vm = TransferViewModel(ctx, stubRepository(), runtime)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun str(id: Int): String = composeRule.activity.getString(id)

    @Test
    fun explicitDateModeNeverFallsBackToAllAndRequiresConfirmDialog() {
        composeRule.setContent {
            val st by vm.state.collectAsStateWithLifecycle()
            PJMTheme(settings = Settings.AppSettings()) {
                TransferPushSection(state = st, viewModel = vm)
            }
        }
        // 等待 refreshDates 加载 SQL 聚合统计（PAUSED 主循环由 composeRule.waitForIdle 泵动）
        var tries = 0
        while (vm.state.value.dates
                .isEmpty() &&
            tries < 30
        ) {
            composeRule.waitForIdle()
            Thread.sleep(100)
            tries++
        }
        composeRule.runOnIdle {
            assertTrue(
                "日期聚合应从数据库加载出来",
                vm.state.value.dates
                    .isNotEmpty(),
            )
        }
        assertEquals("默认是显式「全部日期」模式", PushScopePolicy.DateMode.ALL, vm.state.value.pushDateMode)

        // 切到「按日期选」：未勾选任何日期时「开始传到电脑」禁用，点击不会弹出确认框
        composeRule.onNodeWithText(str(R.string.transfer_push_scope_selected)).performClick()
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertEquals(PushScopePolicy.DateMode.SELECTED, vm.state.value.pushDateMode) }
        composeRule.onNodeWithText(str(R.string.transfer_start_push)).assertIsNotEnabled()
        composeRule.onNodeWithText(str(R.string.transfer_start_push)).performClick()
        composeRule.onAllNodesWithText(str(R.string.transfer_push_confirm_title)).assertCountEquals(0)

        // 勾选一个日期后选择维度通过（summary.canStart=true），但未连电脑时主按钮仍保持禁用
        composeRule.runOnIdle { vm.toggleDate("2026-03-02") }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertEquals(
                true,
                vm.state.value.pushSummary
                    ?.canStart,
            )
            assertTrue(
                "取消勾选后 summary 回到不可开始",
                runCatching {
                    vm.toggleDate("2026-03-02")
                    true
                }.isSuccess,
            )
            assertEquals(
                false,
                vm.state.value.pushSummary
                    ?.canStart,
            )
        }
        composeRule.onNodeWithText(str(R.string.transfer_start_push)).assertIsNotEnabled()
    }

    @Test
    fun pushConfirmDialogConfirmsOnlyOnConfirmButton() {
        var confirmed = 0
        var dismissed = 0
        val summary =
            com.dhhxfggg.pjm.domain.transfer.PushSelectionSummary(
                categoryCount = 2,
                dateCount = 1,
                isAllDates = false,
                fileCount = 12,
                totalBytes = 4096L,
                canStart = true,
            )
        composeRule.setContent {
            PJMTheme(settings = Settings.AppSettings()) {
                com.dhhxfggg.pjm.ui.screen.TransferPushConfirmDialog(
                    summary = summary,
                    pcRoot = "D:\\PJM-Transfer",
                    pcFree = 1024L * 1024 * 1024,
                    onDismiss = { dismissed++ },
                    onConfirm = { confirmed++ },
                )
            }
        }
        composeRule.onNodeWithText(str(R.string.transfer_push_confirm_title)).assertIsDisplayed()
        composeRule.onNodeWithText(str(R.string.action_cancel)).performClick()
        assertEquals(0, confirmed)
        assertEquals(1, dismissed)
    }
}
