package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.reader.BookChapter
import com.dhhxfggg.pjm.domain.reader.BookDocument
import com.dhhxfggg.pjm.domain.reader.BookFormat
import com.dhhxfggg.pjm.ui.screen.ReaderFontFamily
import com.dhhxfggg.pjm.ui.screen.TapTurnMode
import com.dhhxfggg.pjm.ui.screen.detectHeadingIndices
import com.dhhxfggg.pjm.ui.screen.firstSourceAtLeast
import com.dhhxfggg.pjm.ui.screen.localWindowRange
import com.dhhxfggg.pjm.ui.screen.readPageCache
import com.dhhxfggg.pjm.ui.screen.writePageCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 页缓存往返、窗口计算与标题识别回归测试。
 */
class ReaderPagingTest {
    @Test
    fun firstSourceAtLeastFindsLowerBoundInMonotonicMapping() {
        val mapping = intArrayOf(0, 2, 2, 5, 9)
        assertEquals(0, firstSourceAtLeast(mapping, 0))
        assertEquals(1, firstSourceAtLeast(mapping, 1))
        assertEquals(1, firstSourceAtLeast(mapping, 2))
        assertEquals(3, firstSourceAtLeast(mapping, 3))
        assertEquals(4, firstSourceAtLeast(mapping, 9))
        assertEquals(-1, firstSourceAtLeast(mapping, 10))
        assertEquals(-1, firstSourceAtLeast(intArrayOf(), 1))
    }

    @Test
    fun pageCacheRoundTripsSplitMapping() {
        // 必须放在独立的私有目录里：writePageCache 会清理 parentFile 下最老的 40+ 文件，
        // 若直接放系统 %TEMP% 根目录，多文件跑单测时它会把刚创建（0 字节最旧）的临时文件自己删掉。
        val dir =
            java.nio.file.Files
                .createTempDirectory("pjm-pagecache-test-")
                .toFile()
        try {
            val file = File(dir, "roundtrip.pag")
            val starts = listOf(0, 5, 9)
            val sources = intArrayOf(0, 0, 1, 2, 2, 3)
            val ranges =
                listOf(
                    0 to 120,
                    120 to 240,
                    0 to 80,
                    0 to 100,
                    100 to 200,
                    0 to 60,
                )
            writePageCache(file, 10, starts, sources, ranges)

            val restored = readPageCache(file, 10)
            assertNotNull("缓存必须可读", restored)
            assertEquals(starts, restored!!.starts)
            assertEquals(sources.toList(), restored.sourceOfDisplay.toList())
            assertEquals(ranges, restored.displayRanges)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun pageCacheMissesWhenSourceCountChanged() {
        val dir =
            java.nio.file.Files
                .createTempDirectory("pjm-pagecache-test-")
                .toFile()
        try {
            val file = File(dir, "mismatch.pag")
            writePageCache(file, 10, listOf(0, 5), intArrayOf(0, 1), listOf(0 to 10, 0 to 20))
            assertNull(readPageCache(file, 11))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun localWindowRangeCoversAnchorAndSnapsToNearbyChapter() {
        val chapters =
            listOf(
                BookChapter("第一章", 0),
                BookChapter("第二章", 980),
                BookChapter("第三章", 1120),
            )
        val range = localWindowRange(2000, 1050, chapters)
        assertTrue("窗口必须包含锚点", 1050 in range)
        assertTrue("窗口起点应包含附近章节起始", range.first <= 980)
        assertTrue("窗口终点应包住下一章前正文", range.last >= 1120)
    }

    @Test
    fun detectHeadingIndicesOnlyMarksActualTitles() {
        val doc =
            BookDocument(
                format = BookFormat.TXT,
                paragraphs =
                    listOf(
                        "第一章 风起",
                        "这是普通正文第一段。",
                        "第二章 云涌",
                        "这是普通正文第二段。",
                    ),
                chapters =
                    listOf(
                        BookChapter("第一章 风起", 0),
                        BookChapter("第二章 云涌", 2),
                    ),
            )
        val headings = detectHeadingIndices(doc)
        assertEquals(setOf(0, 2), headings)
    }

    @Test
    fun readerEnumMappingsFallbackSafely() {
        assertEquals(ReaderFontFamily.Serif, ReaderFontFamily.fromName("unknown"))
        assertEquals(ReaderFontFamily.Mono, ReaderFontFamily.fromName("Mono"))
        assertEquals(TapTurnMode.Sides, TapTurnMode.fromName(null))
        assertEquals(TapTurnMode.OneHandNext, TapTurnMode.fromName("OneHandNext"))
    }
}
