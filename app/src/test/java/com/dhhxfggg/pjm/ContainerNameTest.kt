package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.util.FileUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 容器名判定与扩展名解析的回归测试。
 *
 * 回归目标：getFileExtension 曾用 contains(".pjm.") 判容器，
 * 而正确的规则是「以 .pjm 结尾」或「以 .pjm.<数字> 结尾（分卷）」。两者边界不同：
 *  - report.pjm.pdf / a.pjm.zip 这类「名字里含 .pjm.」的普通文件被误判成容器，
 *    于是归进「容器」分类、点开走解密路径失败；
 *  - 而严格正则不会误判。
 * 现在 FileUtils.isPjmFile 是唯一判定入口，扩展名与分类都从它派生。
 */
class ContainerNameTest {
    @Test
    fun plainContainerIsRecognized() {
        assertTrue(FileUtils.isPjmFile("Export_20260101_120000000.pjm"))
        assertEquals("pjm", FileUtils.getFileExtension("Export_20260101_120000000.pjm"))
    }

    @Test
    fun volumeContainerIsRecognized() {
        assertTrue(FileUtils.isPjmFile("Export_20260101_120000000.pjm.1"))
        assertTrue(FileUtils.isPjmFile("Export_20260101_120000000.pjm.12"))
        assertEquals(
            "分卷号不能被当成扩展名",
            "pjm",
            FileUtils.getFileExtension("Export_20260101_120000000.pjm.3"),
        )
    }

    @Test
    fun namesMerelyContainingPjmSpanAreNotContainers() {
        // 这是旧实现的实际误判点
        assertFalse("report.pjm.pdf 不是容器", FileUtils.isPjmFile("report.pjm.pdf"))
        assertFalse("a.pjm.zip 不是容器", FileUtils.isPjmFile("a.pjm.zip"))
        assertEquals("report.pjm.pdf 的扩展名是 pdf", "pdf", FileUtils.getFileExtension("report.pjm.pdf"))
        assertEquals("a.pjm.zip 的扩展名是 zip", "zip", FileUtils.getFileExtension("a.pjm.zip"))
    }

    @Test
    fun volumeSuffixMustBeNumeric() {
        assertFalse("分卷号必须是数字", FileUtils.isPjmFile("x.pjm.abc"))
        assertFalse(".pjm 后跟非数字后缀不是容器", FileUtils.isPjmFile("x.pjm.bak"))
    }

    @Test
    fun oldStyleContainerStillRecognized() {
        assertTrue(FileUtils.isPjmFile("X.pjm"))
        assertTrue(FileUtils.isPjmFile("X.PJM"))
        assertTrue(FileUtils.isPjmFile("X.pjm.1"))
    }
}
