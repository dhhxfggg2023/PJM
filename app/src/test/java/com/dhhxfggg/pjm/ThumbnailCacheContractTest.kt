package com.dhhxfggg.pjm

import android.app.Application
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.util.ThumbnailCache
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 缩略图缓存的落盘契约（O9）：原子写、尺寸双向受限、清理。
 *
 * 这些规则以前只有间接覆盖（走完整的图片缩略图链路）。
 * 它们坏掉时的症状都很安静：截断的 JPEG 被当成有效缓存（列表一直显示半张图）、
 * 超长图不缩放（列表滚动 OOM）、写失败留下垃圾文件。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ThumbnailCacheContractTest {
    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        ThumbnailCache.clearAll(app)
    }

    @After
    fun tearDown() {
        ThumbnailCache.clearAll(app)
    }

    @Test
    fun writeAtomicReplacesTargetAndLeavesNoTempFiles() {
        val dir = ThumbnailCache.thumbDir(app)
        val target = File(dir, "t.jpg")
        target.writeText("old")

        ThumbnailCache.writeAtomic(target) { stream -> stream.write("new".toByteArray()) }

        assertEquals("目标文件内容必须被整体替换", "new", target.readText())
        val leftovers = dir.listFiles()?.filter { it.name.endsWith(".tmp") }.orEmpty()
        assertTrue("临时文件必须被清理，不能留下垃圾: $leftovers", leftovers.isEmpty())
    }

    @Test
    fun writeAtomicKeepsOldFileWhenWritingFails() {
        val dir = ThumbnailCache.thumbDir(app)
        val target = File(dir, "keep.jpg")
        target.writeText("good")

        runCatching {
            ThumbnailCache.writeAtomic(target) { stream ->
                stream.write("partial".toByteArray())
                error("写入中途失败（模拟磁盘满/进程被杀）")
            }
        }

        assertEquals("写失败时旧缩略图必须完整保留（原子替换的意义）", "good", target.readText())
        val leftovers = dir.listFiles()?.filter { it.name.endsWith(".tmp") }.orEmpty()
        assertTrue("失败路径也必须清理临时文件", leftovers.isEmpty())
    }

    @Test
    fun scaleDownLimitsBothWidthAndHeight() {
        // 只按宽度缩放会放过超长图：640×20000 宽度已达标，高度一点没降（#84）
        val tall = Bitmap.createBitmap(640, 2000, Bitmap.Config.ARGB_8888)
        val scaledTall = ThumbnailCache.scaleDown(tall, 512)
        assertTrue("超长图必须被高度限制压下来: ${scaledTall.width}x${scaledTall.height}", scaledTall.height <= ThumbnailCache.MAX_HEIGHT)
        assertTrue("缩放后宽度也要受限", scaledTall.width <= 512)

        val wide = Bitmap.createBitmap(4000, 400, Bitmap.Config.ARGB_8888)
        val scaledWide = ThumbnailCache.scaleDown(wide, 512)
        assertTrue("超宽图必须被宽度限制压下来", scaledWide.width <= 512)
        assertTrue("等比缩放：高度不能被压成 0", scaledWide.height >= 1)
    }

    @Test
    fun scaleDownReturnsSameBitmapWhenAlreadySmallEnough() {
        val small = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        val result = ThumbnailCache.scaleDown(small, 512)
        assertTrue("尺寸已达标时应原样返回，避免无谓的重新分配", result === small)
        ThumbnailCache.recycleIfDistinct(result, small)
        assertFalse("同一对象不得被 recycle（会抛 recycled bitmap 异常）", small.isRecycled)
    }

    @Test
    fun recycleIfDistinctRecyclesOnlyDifferentBitmaps() {
        val owner = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        val candidate = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        ThumbnailCache.recycleIfDistinct(candidate, owner)
        assertTrue("不同的中间 Bitmap 必须被回收（否则 4K 帧堆积数十 MB 原生内存）", candidate.isRecycled)
        assertFalse("owner 不能被误回收", owner.isRecycled)
        ThumbnailCache.recycleIfDistinct(null, owner)
        assertFalse("null 候选值不应影响 owner", owner.isRecycled)
    }

    @Test
    fun clearAllRemovesEverythingInThumbDir() {
        val dir = ThumbnailCache.thumbDir(app)
        File(dir, "a.jpg").writeText("a")
        File(dir, "b.jpg").writeText("b")
        assertNotNull(dir.listFiles())

        ThumbnailCache.clearAll(app)
        assertTrue("清空后目录里不应残留文件", dir.listFiles().orEmpty().isEmpty())
    }
}
