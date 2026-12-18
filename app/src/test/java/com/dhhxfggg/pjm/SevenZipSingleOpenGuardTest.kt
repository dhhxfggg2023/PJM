package com.dhhxfggg.pjm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 7z 解压「只打开一次」的源码级守卫。
 *
 * 旧实现：dispatch 先调 ArchiveSpacePrecheck.precheckSevenZ 打开一个 SevenZFile 读条目表并关闭，
 * 再由 extract7z 里 builder.get() 重新打开一次，头部加密/大条目表的 7z 被完整解析两遍。
 * 现在这两步共用同一个 SevenZFile：dispatch 打开一次，precheckSevenZFile 与
 * SevenZipEntryExtractor.extract 都接收该实例，后者在 finally 里负责关闭。
 */
class SevenZipSingleOpenGuardTest {
    private fun read(path: String) = File("src/main/java/com/dhhxfggg/pjm/domain/util/$path").readText(Charsets.UTF_8)

    @Test
    fun dispatchUsesOneSharedSevenZFileForPrecheckAndExtraction() {
        val utils = read("SevenZipUtils.kt")
        assertTrue(
            "7z 通道必须通过 openSevenZ 打开一次",
            utils.contains("ArchiveSpacePrecheck.openSevenZ(channel, password)"),
        )
        assertTrue(
            "预检必须复用已打开的实例（precheckSevenZFile）",
            utils.contains("ArchiveSpacePrecheck.precheckSevenZFile(context, s7f, archiveSize)"),
        )
        assertTrue(
            "解压必须复用同一个实例（SevenZipEntryExtractor.extract(..., s7f, ...)）",
            utils.contains("SevenZipEntryExtractor.extract(context, s7f, password, fileName, onStatus, onProgress, onEntry)"),
        )
        assertFalse(
            "dispatch/extract 路径不得再自己 new 一个 SevenZFile 打开第二遍",
            utils.contains("SevenZFile.builder()"),
        )
        assertFalse(
            "不得再调用会另开流读条目表的旧预检 precheckSevenZ(context, probeUri, ...)",
            utils.contains("precheckSevenZ(context, probeUri"),
        )
    }

    @Test
    fun extractorOwnsClosingTheSharedFile() {
        val extractor = read("SevenZipEntryExtractor.kt")
        assertFalse("解压器不得自己再打开一个 SevenZFile", extractor.contains("SevenZFile.builder()"))
        assertTrue("解压器必须在 finally 里关闭传入的 SevenZFile", extractor.contains("runCatching { s7f.close() }"))
    }
}
