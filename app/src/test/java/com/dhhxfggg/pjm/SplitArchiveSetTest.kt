package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.util.SplitArchiveSet
import com.dhhxfggg.pjm.domain.util.SplitArchiveSet.Style
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 分卷压缩包的命名识别与分组。
 *
 * 回归目标：分卷**曾被逐卷当成独立文件**入库 ——
 * `X.zip.001` 的扩展名是 `001`，不在压缩包后缀表里，于是整组落进「其他」分类，
 * 用户选中的明明是压缩包却一点都没解开。
 *
 * 这一层是纯函数，所以判据可以钉得很死：哪几卷算一组、顺序是什么、
 * 缺卷时必须判成「不完整」（而不是拼出一个坏包）。
 */
class SplitArchiveSetTest {
    @Test
    fun numberedSuffix_formsOneCompleteGroup() {
        val groups = SplitArchiveSet.groups(listOf("电影.zip.002", "电影.zip.001", "电影.zip.003"))
        assertEquals("三卷应归为一组", 1, groups.size)
        val g = groups.single()
        assertEquals(Style.NUMERIC_SUFFIX, g.style)
        assertEquals("电影.zip", g.base)
        assertEquals("卷序必须按卷号排，而不是按用户选择的顺序", listOf(1, 2, 3), g.indexes)
        assertTrue("001..003 连续且从 1 起，应判为完整", g.complete)
        assertEquals("内层扩展名决定解压通道", com.dhhxfggg.pjm.domain.util.SevenZipUtils.ArchiveFormat.ZIP, g.format)
    }

    @Test
    fun missingMiddleVolume_isIncomplete() {
        val groups = SplitArchiveSet.groups(listOf("电影.7z.001", "电影.7z.003"))
        val g = groups.single()
        assertFalse("缺第 2 卷时拼出来的字节流是坏的，必须判为不完整", g.complete)
        assertEquals(com.dhhxfggg.pjm.domain.util.SevenZipUtils.ArchiveFormat.SEVEN_Z, g.format)
    }

    @Test
    fun missingFirstVolume_isIncomplete() {
        val groups = SplitArchiveSet.groups(listOf("电影.zip.002", "电影.zip.003"))
        assertFalse("没有首卷就没有 ZIP 头", groups.single().complete)
    }

    @Test
    fun pkzipSpan_putsZipLast() {
        val groups = SplitArchiveSet.groups(listOf("资料.zip", "资料.z02", "资料.z01"))
        val g = groups.single()
        assertEquals(Style.PKZIP_SPAN, g.style)
        assertEquals("末卷 .zip 必须排在最后", SplitArchiveSet.LAST_SPAN_INDEX, g.indexes.last())
        assertEquals(listOf(1, 2, SplitArchiveSet.LAST_SPAN_INDEX), g.indexes)
        assertTrue(g.complete)
    }

    @Test
    fun pkzipSpanWithoutLastSegment_isIncomplete() {
        val groups = SplitArchiveSet.groups(listOf("资料.z01", "资料.z02"))
        assertFalse("缺末卷时没有中央目录", groups.single().complete)
    }

    @Test
    fun plainZip_isNotTreatedAsSpan() {
        // 单独一个 .zip 是普通压缩包：不能被当成「缺了前几卷的分卷」而拒绝解压
        assertTrue(SplitArchiveSet.groups(listOf("资料.zip", "别的.zip")).isEmpty())
        assertNull(SplitArchiveSet.parse("资料.zip"))
    }

    @Test
    fun rarParts_formOneGroup() {
        val groups = SplitArchiveSet.groups(listOf("专辑.part2.rar", "专辑.part1.rar"))
        val g = groups.single()
        assertEquals(Style.RAR_PART, g.style)
        assertEquals(listOf(1, 2), g.indexes)
        assertTrue(g.complete)
        assertEquals("专辑", g.base)
    }

    @Test
    fun singleVolume_isNotAGroup() {
        // 一卷无从「分卷」：仍走原来的单文件路径，由调用方按普通文件入库
        assertTrue(SplitArchiveSet.groups(listOf("电影.zip.001")).isEmpty())
        assertNotNull(SplitArchiveSet.parse("电影.zip.001"))
    }

    @Test
    fun pjmVolumes_areNeverGrouped() {
        // .pjm 的每一卷都是独立完整的加密容器，拼接反而会解坏
        assertTrue(SplitArchiveSet.groups(listOf("备份.pjm.001", "备份.pjm.002")).isEmpty())
        assertNull(SplitArchiveSet.parse("备份.pjm.001"))
        assertNull(SplitArchiveSet.parse("备份.pjm.1"))
    }

    @Test
    fun twoDigitNumbers_areNotVolumes() {
        // `X.12` 这种两位数字更像普通文件名：只认三位卷号，避免误伤
        assertNull(SplitArchiveSet.parse("第12集.mp4.12"))
    }
}
