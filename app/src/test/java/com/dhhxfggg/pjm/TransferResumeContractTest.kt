package com.dhhxfggg.pjm

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** S31：两端必须同时提供已传清单查询与调用，避免只改一端导致静默全量重传。 */
class TransferResumeContractTest {
    @Test
    fun pcAndPhoneAgreeOnPushedKeysEndpoint() {
        val pc = File("../tools/pc-link/PJM-Link.ps1").readText(Charsets.UTF_8)
        val client = File("src/main/java/com/dhhxfggg/pjm/domain/transfer/PcLinkClient.kt").readText(Charsets.UTF_8)
        val vm = File("src/main/java/com/dhhxfggg/pjm/ui/viewmodel/TransferViewModel.kt").readText(Charsets.UTF_8)
        assertTrue("电脑端必须提供 /api/pc/pushed 查询", pc.contains("'/api/pc/pushed'"))
        assertTrue("客户端必须请求 /api/pc/pushed", File("src/main/java/com/dhhxfggg/pjm/domain/transfer/PushResumeFilter.kt").readText(Charsets.UTF_8).contains("/api/pc/pushed"))
        assertTrue("发送计划必须用 PushResumeFilter 流式交集预筛电脑已传键", vm.contains("PushResumeFilter.intersectStream") && vm.contains("PushResumeFilter.scopeQuery"))
        assertTrue("上传执行必须走分页流式 PushPushPlanRunner 防止全表载入", vm.contains("TransferPushPlanRunner.run("))
        val importRunner = File("src/main/java/com/dhhxfggg/pjm/domain/transfer/TransferImportRunner.kt").readText(Charsets.UTF_8)
        assertTrue("取回文件必须恢复原始 mtime 保持旧文件语义", importRunner.contains("part.setLastModified(stamp)") && importRunner.contains("TransferSpaceGuard.precheck("))
    }
}
