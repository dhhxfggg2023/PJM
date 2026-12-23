package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.domain.util.ImageThumbnailGenerator
import com.dhhxfggg.pjm.domain.util.ThumbnailCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 缩略图「该不该生成、叫什么名字」的纯判定（O9）。
 *
 * 这两条判定决定了两件互相关联的事：
 *  - 该不该生成：判错会让 SVG/GIF 被当成静态图截帧，动画变静止、矢量图糊成位图；
 *  - 叫什么名字：判错会让同一文件在不同时间拿到不同文件名，缓存永远命中不了，
 *    后台同步每轮都把全库重新生成一遍。
 */
class ThumbnailNamingTest {
    private fun entity(
        name: String,
        relativePath: String = "files/$name",
        size: Long = 1024L,
        lastModified: Long = 1_700_000_000_000L,
    ) = FileEntity(
        relativePath = relativePath,
        name = name,
        category = "image",
        size = size,
        lastModified = lastModified,
        isImage = true,
        extension = name.substringAfterLast('.', ""),
        contentHash = null,
    )

    @Test
    fun svgAndGifAreNotEligibleForStaticThumbnails() {
        assertFalse("SVG 是矢量图，应留给 Coil 的矢量解码器", ImageThumbnailGenerator.isEligible(entity("icon.svg")))
        assertFalse("GIF 可能多帧，应留给动画解码器", ImageThumbnailGenerator.isEligible(entity("anim.gif")))
        assertTrue("普通栅格图应可生成", ImageThumbnailGenerator.isEligible(entity("photo.jpg")))
        assertTrue("大写扩展名同样要认", ImageThumbnailGenerator.isEligible(entity("PHOTO.PNG")))
        assertFalse("非图片不该走图片缩略图", ImageThumbnailGenerator.isEligible(entity("doc.pdf")))
    }

    @Test
    fun videoIsAlwaysEligibleRegardlessOfImageRules() {
        assertTrue("视频缩略图走另一条链路，必须被认作可生成", ThumbnailCache.canGenerateThumbnail(entity("clip.mp4")))
        assertTrue("图片同理", ThumbnailCache.canGenerateThumbnail(entity("photo.webp")))
        assertFalse("SVG 两条链路都不该接（矢量图没有可截的帧）", ThumbnailCache.canGenerateThumbnail(entity("icon.svg")))
        assertFalse("文本文件不该生成缩略图", ThumbnailCache.canGenerateThumbnail(entity("readme.txt")))
    }

    @Test
    fun thumbnailNameIsStableForTheSameFile() {
        val a = entity("photo.jpg")
        val b = entity("photo.jpg")
        assertEquals("同一文件两次取得的名字必须一致，否则缓存永远命中不了", ThumbnailCache.thumbName(a), ThumbnailCache.thumbName(b))
        assertTrue("缩略图是 JPEG，扩展名固定", ThumbnailCache.thumbName(a).endsWith(".jpg"))
    }

    @Test
    fun thumbnailNameChangesWhenContentChanges() {
        // 换掉内容（大小/修改时间变了）却沿用旧文件名，用户会一直看到上一张图
        val original = entity("photo.jpg")
        val replaced = entity("photo.jpg", size = 2048L)
        assertTrue("内容变了，缓存键也要变", ThumbnailCache.thumbName(original) != ThumbnailCache.thumbName(replaced))
    }

    @Test
    fun thumbnailNameIsScopedToTheFileNotJustItsName() {
        // 不同目录下的同名文件不能共用一个缩略图
        val first = entity("photo.jpg", relativePath = "a/photo.jpg")
        val second = entity("photo.jpg", relativePath = "b/photo.jpg")
        assertTrue("同名不同路径必须区分开", ThumbnailCache.thumbName(first) != ThumbnailCache.thumbName(second))
    }

    @Test
    fun memoryCacheKeysCoverEveryRequestedSize() {
        val keys = ThumbnailCache.memoryCacheKeys(entity("photo.jpg"))
        assertEquals("内存键要覆盖界面用到的全部尺寸，漏一个就会留下删不掉的旧图", 4, keys.size)
        assertTrue("键必须带上基准缓存键前缀", keys.all { it.startsWith(ThumbnailCache.thumbName(entity("photo.jpg")).removeSuffix(".jpg")) })
        assertTrue("每个尺寸各一个键", keys.toSet().size == keys.size)
    }

    @Test
    fun videoExtensionsAreRecognised() {
        listOf("a.mp4", "a.mkv", "a.webm", "a.mov").forEach {
            assertTrue("$it 应被认作视频", FileUtils.isVideoFile(it))
        }
        assertFalse("图片不是视频", FileUtils.isVideoFile("a.jpg"))
    }
}
