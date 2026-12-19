package com.dhhxfggg.pjm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 分卷拼接/落盘失败必须报 FAILED，不能降级成 NOT_AN_ARCHIVE 按普通文件入库。
 */
class SplitArchiveFailureGuardTest {
    @Test
    fun splitJoinAndWriteFailuresAreReportedAsFailed() {
        val source = File("src/main/java/com/dhhxfggg/pjm/domain/util/SplitArchiveReader.kt").readText(Charsets.UTF_8)
        val body = source.substring(source.indexOf("private suspend fun extractJoined"))
        assertTrue("拼接失败必须报 FAILED", body.contains("分卷拼接失败") && body.contains("ExtractOutcome.FAILED"))
        assertTrue("分卷落盘失败必须报 FAILED", body.contains("分卷落盘失败") && body.contains("ExtractOutcome.FAILED"))
        assertFalse("拼接/落盘失败不得再降级成 NOT_AN_ARCHIVE", body.contains("分卷落盘失败: \" + group.base, e)\n                return SevenZipUtils.ExtractOutcome.NOT_AN_ARCHIVE"))
    }
}
