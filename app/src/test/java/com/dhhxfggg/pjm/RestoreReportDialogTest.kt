package com.dhhxfggg.pjm

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dhhxfggg.pjm.data.model.Settings
import com.dhhxfggg.pjm.domain.backup.RestoreFailureReason
import com.dhhxfggg.pjm.domain.backup.RestoreReport
import com.dhhxfggg.pjm.ui.component.RestoreReportDialog
import com.dhhxfggg.pjm.ui.theme.PJMTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 冷启动恢复结论弹窗的三态呈现与确认回调。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class RestoreReportDialogTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun str(
        id: Int,
        vararg args: Any,
    ) = composeRule.activity.getString(id, *args)

    @Test
    fun successReportShowsSummaryAndDismisses() {
        var dismissed = false
        composeRule.setContent {
            PJMTheme(settings = Settings.AppSettings()) {
                RestoreReportDialog(
                    report = RestoreReport(success = true, restoredCounts = mapOf("memoryHot" to 12, "memoryArchive" to 3, "knowledge" to 2, "providers" to 4)),
                    onDismiss = { dismissed = true },
                )
            }
        }
        composeRule.onNodeWithText(str(R.string.pjm_restore_report_success_title)).assertIsDisplayed()
        composeRule.onNodeWithText(str(R.string.pjm_restore_report_success_detail, 12, 3, 2, 4)).assertIsDisplayed()
        composeRule.onNodeWithText(str(R.string.pjm_restore_report_dismiss)).performClick()
        assertEquals(true, dismissed)
    }

    @Test
    fun failedWithCleanRollbackShowsReasonAndRollbackNotice() {
        composeRule.setContent {
            PJMTheme(settings = Settings.AppSettings()) {
                RestoreReportDialog(
                    report = RestoreReport(success = false, failureReason = RestoreFailureReason.BAD_PASSWORD, rollbackAttempted = true),
                    onDismiss = {},
                )
            }
        }
        composeRule.onNodeWithText(str(R.string.pjm_restore_report_failed_title)).assertIsDisplayed()
        composeRule.onNodeWithText(str(R.string.pjm_restore_report_bad_password)).assertIsDisplayed()
        composeRule.onNodeWithText(str(R.string.pjm_restore_report_rolled_back)).assertIsDisplayed()
    }

    @Test
    fun failedWithRollbackErrorsShowsFailedStepsAndRetentionNotice() {
        composeRule.setContent {
            PJMTheme(settings = Settings.AppSettings()) {
                RestoreReportDialog(
                    report =
                        RestoreReport(
                            success = false,
                            failureReason = RestoreFailureReason.IO_ERROR,
                            rollbackAttempted = true,
                            rollbackFailedSteps = listOf("database", "knowledge"),
                            rollbackBackupRetained = true,
                        ),
                    onDismiss = {},
                )
            }
        }
        composeRule.onNodeWithText(str(R.string.pjm_restore_report_io_error)).assertIsDisplayed()
        composeRule.onNodeWithText(str(R.string.pjm_restore_report_rollback_failed, str(R.string.pjm_restore_step_database) + "、" + str(R.string.pjm_restore_step_knowledge))).assertIsDisplayed()
        composeRule.onNodeWithText(str(R.string.pjm_restore_report_rollback_retained)).assertIsDisplayed()
    }
}
