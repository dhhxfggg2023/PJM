package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.util.aspectRatioOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * 查重的宽高比闸门必须对「转没转」不敏感。
 *
 * ### 防的是什么
 * 指纹里的宽高来自旋转**前**的 bounds，而 dHash 用的是旋转**后**的 Bitmap。
 * 一张带 90° 旋转标签的原图（4000×3000）与它的缩略图（800×1067）：
 * 直接比 width / height 得到 1.333 与 0.750，相对差 78% ——
 * 查重里 3% 的闸门会把这**一对真重复**判成「不可能是同一张图」，
 * 于是旋转照片的重复永远查不出来。门禁、编译、其它单测都不会红。
 */
class AspectRatioOrientationTest {
    @Test
    fun rotatedPairEndsUpWithTheSameRatio() {
        val original = aspectRatioOf(4000, 3000) // 3:4 横图
        val rotatedThumb = aspectRatioOf(800, 1067) // 同一张图按 EXIF 转 90° 后的尺寸
        val relative = abs(original - rotatedThumb) / maxOf(original, rotatedThumb)
        assertTrue(
            "旋转后的同一张图必须落在 3% 以内，实际 $original vs $rotatedThumb（相对差 $relative）",
            relative <= 0.03f,
        )
    }

    @Test
    fun differentFramesAreStillDifferent() {
        // 16:9 与 4:3：真的不同画幅，必须继续被 3% 闸门挡住
        val wide = aspectRatioOf(1920, 1080)
        val classic = aspectRatioOf(4000, 3000)
        val relative = abs(wide - classic) / maxOf(wide, classic)
        assertTrue("16:9 与 4:3 不能被当成同一画幅，相对差 $relative", relative > 0.03f)
    }

    @Test
    fun squareAndDegenerateInputsAreSafe() {
        assertEquals(1f, aspectRatioOf(500, 500), 0.0001f)
        // 任一维缺失时算「不知道比例」：返回 1.0，不产生除零 / Infinity，也不造出 800 这种假比值
        assertEquals(1f, aspectRatioOf(0, 0), 0.0001f)
        assertEquals(1f, aspectRatioOf(0, 800), 0.0001f)
        assertEquals(1f, aspectRatioOf(1920, 0), 0.0001f)
    }
}
