package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.util.SevenZipUtils
import com.dhhxfggg.pjm.domain.util.SevenZipUtils.ExtractOutcome
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 解压结果归类测试（纯规则层）。
 *
 * 规则最终演进为：**看文件头魔数 + 已解出条目数**，不看异常措辞。
 *
 * 原因（两次踩坑的结论）：
 *  1. 最初只按异常类型判断，把 ZipException / EOFException 当成「不是压缩包」，
 *     于是「解出过内容之后才失败」会被降级 → 坏包按普通文件入库、失败数为 0。
 *  2. 后来改成「看异常消息里有 Error reading Zip content」，
 *     但 commons-compress 1.27 用**同一条消息**表示「EOCD 损坏」和「压根不是 zip」，
 *     结果最常见的「下载不完整的 zip」反而被降级，比修复前更糟。
 *
 * 所以最终判据与异常无关：
 *  - 魔数命中（PK\x03\x04 / 7z / Rar!）= 它确实是压缩包 → 失败就报失败；
 *  - 魔数不命中且一个条目都没解出来 = 名字像压缩包、内容是别的 → 回退普通入库。
 */
class SevenZipOutcomeTest {
    // ---- 魔数不命中：允许回退普通入库 ----

    @Test
    fun unrecognizedContentWithNothingExtractedFallsBackToPlainFile() {
        assertEquals(
            "文件头不是任何压缩包格式、且一个条目都没解出来：按普通文件入库",
            ExtractOutcome.NOT_AN_ARCHIVE,
            SevenZipUtils.classifyFailure(extractedEntries = 0, looksLikeArchive = false),
        )
    }

    // ---- 魔数命中：任何失败都必须上报 ----

    @Test
    fun damagedArchiveIsAlwaysAFailure() {
        assertEquals(
            "文件头是压缩包魔数却打不开（截断/损坏），必须报失败并计入失败数",
            ExtractOutcome.FAILED,
            SevenZipUtils.classifyFailure(extractedEntries = 0, looksLikeArchive = true),
        )
    }

    @Test
    fun failureAfterPartialExtractionIsAlwaysAFailure() {
        assertEquals(
            ExtractOutcome.FAILED,
            SevenZipUtils.classifyFailure(extractedEntries = 3, looksLikeArchive = true),
        )
        // 即使魔数判定失败（例如头部读取失败），只要已经解出过内容就必须报失败
        assertEquals(
            "已经解出过条目就说明它是压缩包，后续失败不能降级",
            ExtractOutcome.FAILED,
            SevenZipUtils.classifyFailure(extractedEntries = 1, looksLikeArchive = false),
        )
    }

    // ---- 旧判定函数保留给其他调用点，行为不应回归 ----

    @Test
    fun existingNotArchiveSignalsStillRecognized() {
        assertEquals(true, SevenZipUtils.isNotArchiveError(SevenZipUtils.NotAnArchiveException("cannot open")))
        assertEquals(true, SevenZipUtils.isNotArchiveError(java.util.zip.ZipException("bad zip")))
        assertEquals(true, SevenZipUtils.isNotArchiveError(java.io.EOFException()))
        assertEquals(true, SevenZipUtils.isNotArchiveError(IllegalArgumentException("bad signature")))
        assertEquals(false, SevenZipUtils.isNotArchiveError(java.io.IOException("disk failure")))
    }
}
