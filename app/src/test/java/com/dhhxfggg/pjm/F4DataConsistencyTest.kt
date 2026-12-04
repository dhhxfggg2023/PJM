package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.ui.viewmodel.buildSizeHistogram
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F4 的纯函数测试。
 *
 * 覆盖三处「出错时不报错、只是结果不对」的缺陷：
 * - 显示名当文件名用时未清洗（#74）：越界路径会落到 cacheDir 之外
 * - 直方图分档时负数脏数据把 0 留在非零档里（#157）：ln(0) 让整张图塌成一档
 * - 应用内提示没有过期时间（#93）：后台的旧消息留到第二天原样弹出
 */
class F4DataConsistencyTest {
    // ---------------- #74 显示名清洗 ----------------

    @Test
    fun pathTraversalInDisplayNameCannotEscapeTheTargetDirectory() {
        // 一个标题写成 ../../../databases/x 的音频：
        // 不清洗时副本会落到 cacheDir 之外（#74）
        val safe = FileUtils.sanitizeFileNameForShare("../../../databases/x.mp3")
        assertFalse("清洗后的名字不能含路径分隔符", safe.contains('/'))
        assertFalse("清洗后的名字不能含路径分隔符", safe.contains('\\'))
        assertFalse("清洗后的名字不能是父目录引用", safe == "..")
        assertEquals("只剩最后一段", "x.mp3", safe)
    }

    @Test
    fun dotDotAloneIsReplaced() {
        assertNotEquals("..", FileUtils.sanitizeFileNameForShare(".."))
        assertNotEquals(".", FileUtils.sanitizeFileNameForShare("."))
    }

    @Test
    fun controlCharactersAndIllegalCharsAreStripped() {
        val safe = FileUtils.sanitizeFileNameForShare("a\u0000b:c*d?e\"f<g>h|i.mp3")
        assertTrue("不能残留 NUL", !safe.contains('\u0000'))
        assertTrue("不能残留冒号", !safe.contains(':'))
        assertTrue("不能残留星号", !safe.contains('*'))
        assertTrue("不能残留问号", !safe.contains('?'))
        assertTrue("不能残留尖括号", !safe.contains('<') || !safe.contains('>'))
        assertTrue("不能残留竖线", !safe.contains('|'))
    }

    @Test
    fun backslashPathIsAlsoStripped() {
        val safe = FileUtils.sanitizeFileNameForShare("..\\..\\evil.mp3")
        assertFalse("反斜杠也是路径分隔符", safe.contains('\\'))
        assertEquals("evil.mp3", safe)
    }

    @Test
    fun emptyNameFallsBackToSafePlaceholder() {
        assertEquals("file", FileUtils.sanitizeFileNameForShare(""))
        assertEquals("file", FileUtils.sanitizeFileNameForShare("   "))
    }

    @Test
    fun longNameIsTruncatedButKeepsExtension() {
        val safe = FileUtils.sanitizeFileNameForShare("a".repeat(500) + ".mp3")
        assertTrue("必须截断到合理长度: " + safe.length, safe.length <= 120)
        assertTrue("扩展名必须保留", safe.endsWith(".mp3"))
    }

    @Test
    fun normalNameIsUnchanged() {
        assertEquals("My Song.mp3", FileUtils.sanitizeFileNameForShare("My Song.mp3"))
    }

    // ---------------- #157 直方图与负数脏数据 ----------------

    @Test
    fun negativeSizesDoNotCollapseTheHistogram() {
        // 旧实现用 sorted.drop(zeroCount) 去掉「前 zeroCount 个」：
        // 负数比 0 小、排在更前面，drop 丢掉的是负数、把 0 留在 nonzero 里，
        // min 变成 0 → ln(0) = -Infinity → 整张直方图塌成一档（#157）。
        val sizes = listOf(-5L, 0L, 100L, 200L, 400L, 800L)
        val histogram = buildSizeHistogram(sizes)
        assertTrue("负数不能把直方图压成一档: " + histogram.buckets, histogram.buckets.size >= 2)
        // 负数是脏数据，不该出现在任何一档里
        assertTrue(
            "负数不应被算进任何档",
            histogram.buckets.all { bucket -> bucket.start >= 0L },
        )
        // 0 字节文件仍单独成档
        assertTrue("0 字节必须单独成档", histogram.buckets.any { it.start == 0L && it.end == 1L })
    }

    @Test
    fun zeroByteFilesStillGetTheirOwnBucketWithNegativePresent() {
        val histogram = buildSizeHistogram(listOf(-1L, 0L, 0L, 500L, 1000L))
        val zeroBucket = histogram.buckets.firstOrNull { it.start == 0L && it.end == 1L }
        assertTrue("0 字节档必须存在", zeroBucket != null)
        assertEquals("0 字节档只能装 0 字节文件", 2, zeroBucket!!.count)
    }

    // ---------------- #93 提示过期 ----------------

    @Test
    fun freshNoticeIsNotExpired() {
        val notice = AppNoticeBus.Notice(title = "刚刚发生")
        assertFalse("刚投递的提示不该过期", AppNoticeBus.isExpired(notice))
    }

    @Test
    fun oldNoticeIsExpired() {
        // 后台凌晨投递的提醒，第二天打开 App 时不该原样弹出（#93）
        val notice =
            AppNoticeBus.Notice(
                title = "很久以前",
                createdAt = System.currentTimeMillis() - AppNoticeBus.MAX_NOTICE_AGE_MS - 60_000L,
            )
        assertTrue("超过有效期必须判定为过期", AppNoticeBus.isExpired(notice))
    }

    @Test
    fun expiredNoticeIsNotPostedToTheBus() {
        AppNoticeBus.clear()
        val stale =
            AppNoticeBus.Notice(
                title = "过期提示",
                createdAt = System.currentTimeMillis() - AppNoticeBus.MAX_NOTICE_AGE_MS - 1_000L,
            )
        AppNoticeBus.post(stale)
        assertTrue("过期提示不该进入总线", AppNoticeBus.currentOrNull() == null)
    }

    @Test
    fun freshNoticeIsPostedToTheBus() {
        AppNoticeBus.clear()
        AppNoticeBus.post(AppNoticeBus.Notice(title = "新提示"))
        assertEquals("新提示", AppNoticeBus.currentOrNull()?.title)
        AppNoticeBus.clear()
    }
}
