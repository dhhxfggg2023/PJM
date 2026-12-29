package com.dhhxfggg.pjm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** S37 上传页交互与内存安全接线契约。 */
class TransferPushScopeUiContractTest {
    @Test
    fun pushPanelOffersCategoriesExplicitDateModeAndConfirmDialog() {
        val pushUi = File("src/main/java/com/dhhxfggg/pjm/ui/screen/TransferPushSection.kt").readText(Charsets.UTF_8)
        assertTrue("必须遍历全部发送分类渲染多选胶囊", pushUi.contains("PushScopePolicy.ALL_CATEGORIES") && pushUi.contains("forEach") && pushUi.contains("togglePushCategory"))
        assertTrue("必须用 PjmSegmented 显式切换全部日期与按日期选", pushUi.contains("PjmSegmented(") && pushUi.contains("DateMode.ALL"))
        assertTrue("必须有明确确认弹窗后才调用 startPushCurrent()", pushUi.contains("TransferPushConfirmDialog(") && pushUi.contains("viewModel.startPushCurrent()"))
        assertFalse("空日期直接 onStart 的旧暗含全传逻辑必须移除", pushUi.contains("onStart(state.selectedDates.toList())"))
    }

    @Test
    fun viewModelDoesNotSpawnMd5CoroutinePerDownloadedFileOrLoadWholeCabinetAtOnce() {
        val vm = File("src/main/java/com/dhhxfggg/pjm/ui/viewmodel/TransferViewModel.kt").readText(Charsets.UTF_8)
        assertFalse("禁止取回每下完 1 个文件就 launch 一个协程算 MD5（3000 个文件即 3000 协程）", vm.contains("val hash = CabinetManager.calculateHash(finalFile)"))
        assertTrue("必须走 TransferImportRunner 统一预检空间与熔断", vm.contains("TransferImportRunner.run("))
        assertTrue("批量结束后必须触发统一的 FingerprintBackfill 慢速队列", vm.contains("FingerprintBackfill.start("))
        assertTrue("上传必须走 TransferPushPlanRunner 分页流式加载", vm.contains("TransferPushPlanRunner.run("))
        assertFalse("禁止 startPush 一次性把 7 个分类全表 getFilesByCategoryOnce 读进内存", vm.contains("repository.getFilesByCategoryOnce(category)"))
        assertFalse("禁止 O(N²) 的 missing.contains(it)", vm.contains("missing.contains(it)"))
    }
}
