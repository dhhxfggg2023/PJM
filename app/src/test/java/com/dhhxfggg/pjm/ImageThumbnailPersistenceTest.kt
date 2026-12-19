package com.dhhxfggg.pjm

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.CacheKeys
import com.dhhxfggg.pjm.domain.util.ImageThumbnailGenerator
import com.dhhxfggg.pjm.domain.util.ThumbnailCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream

/**
 * 图片持久缩略图的回归测试。
 *
 * 背景：[ThumbnailCache] 以前只管视频，图片缩略图由 Coil 直接解码原图且禁用磁盘缓存，
 * 导致几十 MP 的巨图每次冷启动/内存缓存淘汰后都要重新解码，列表慢且 native 内存飙升。
 * 本测试钉住：
 * 1. 图片首次生成后落盘为小尺寸 JPEG，再次取用直接命中缓存、不重复解码；
 * 2. 删除源文件对应的缓存（ThumbnailCache.delete）会一并删掉这张缩略图；
 * 3. SVG/GIF 保留给 Coil 矢量/动画解码器，不生成静态 JPEG；
 * 4. 接线守卫：列表组件按需取持久缩略图、后台同步也补齐图片。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ImageThumbnailPersistenceTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        // 每个用例从干净的缓存目录开始（ThumbnailCache 是进程级单例，但缓存目录随 Context 隔离）
        ThumbnailCache.thumbDir(context).listFiles()?.forEach { it.delete() }
    }

    private fun makeImageEntity(
        name: String,
        width: Int = 800,
        height: Int = 600,
    ): FileEntity {
        val dir = File(File(context.filesDir, "pjm_vault"), "test").apply { mkdirs() }
        val file = File(dir, name)
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val v = (x * 255 / width + y * 128 / height) % 256
                bmp.setPixel(x, y, Color.rgb(v, v, v))
            }
        }
        FileOutputStream(file).use { fos -> bmp.compress(Bitmap.CompressFormat.PNG, 100, fos) }
        bmp.recycle()
        return FileEntity(
            relativePath = "test/$name",
            name = name,
            size = file.length(),
            category = CabinetManager.CAT_IMAGES,
            lastModified = file.lastModified(),
            isImage = true,
            extension = "png",
            contentHash = null,
        )
    }

    @Test
    fun imageThumbnailIsPersistedAsSmallJpegAndReused() {
        val entity = makeImageEntity("big.png")
        val cachedBefore = ThumbnailCache.getThumbnailFile(context, entity)
        assertNull("新入库图片还没有缩略图", cachedBefore)

        val generated = ImageThumbnailGenerator.ensure(context, entity)
        assertNotNull("图片必须能生成持久缩略图", generated)
        val out = generated!!
        assertTrue("缩略图应落盘在 thumbnails 目录", out.parentFile?.name == "thumbnails")
        assertEquals("文件名必须是 CacheKeys 生成的稳定键", CacheKeys.of(entity) + ".jpg", out.name)
        assertTrue("缩略图文件不能为空", out.length() > 0)

        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(out.absolutePath, opts)
        assertTrue("缩略图宽度必须受限（不是原图 800px）: " + opts.outWidth, opts.outWidth in 1..ThumbnailCache.MAX_WIDTH)
        assertTrue("缩略图高度必须受限: " + opts.outHeight, opts.outHeight in 1..ThumbnailCache.MAX_HEIGHT)
        assertTrue("缩略图应明显小于原图", out.length() < File(File(File(context.filesDir, "pjm_vault"), "test"), "big.png").length())

        // 第二次取用必须直接命中缓存：不重新写盘（mtime 不变、getThumbnailFile 返回同一路径）
        val firstModified = out.lastModified()
        val again = ImageThumbnailGenerator.ensure(context, entity)
        assertEquals(out.absolutePath, again?.absolutePath)
        assertEquals("已有缩略图不应被重复解码重写", firstModified, again!!.lastModified())
        assertEquals(out.absolutePath, ThumbnailCache.getThumbnailFile(context, entity)?.absolutePath)
    }

    @Test
    fun deletingSourceEntityRemovesPersistedImageThumbnail() {
        val entity = makeImageEntity("to-delete.png")
        val out = ImageThumbnailGenerator.ensure(context, entity)
        assertNotNull(out)
        assertTrue(out!!.exists())

        // 删除文件时 ThumbnailCache.delete 必须把它一起清掉，不能永久占空间
        ThumbnailCache.delete(context, entity)
        assertFalse("源文件删除后缩略图必须一起消失", out.exists())
        assertNull(ThumbnailCache.getThumbnailFile(context, entity))
    }

    @Test
    fun deletingSourceEntityDropsCoilMemoryCacheEntriesForAllThumbnailSizes() {
        // 真实地建一个 Coil 内存缓存，验证删除时按 FileThumbnail 实际使用的键把它清掉；
        // 旧代码清的是 MemoryCache.Key(绝对路径)，对 cacheKey@size 键从未命中过。
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val memoryCache =
            coil3.memory.MemoryCache
                .Builder()
                .maxSizeBytes(8L * 1024 * 1024)
                .strongReferencesEnabled(true)
                .build()
        val loader =
            coil3.ImageLoader
                .Builder(app)
                .memoryCache(memoryCache)
                .build()
        coil3.SingletonImageLoader.setUnsafe(loader)
        try {
            val entity = makeImageEntity("mem-delete.png")
            val keys = ThumbnailCache.memoryCacheKeys(entity)
            val base = CacheKeys.of(entity)
            assertEquals("应覆盖 FileThumbnail 使用的全部尺寸", listOf(160, 256, 320, 512).map { base + "@" + it }, keys)
            // 占位 Image：删除只关心键是否命中，不关心值内容
            val placeholder =
                object : coil3.Image {
                    override val size: Long = 1L

                    override val width: Int = 1

                    override val height: Int = 1

                    override val shareable: Boolean = false

                    override fun draw(canvas: android.graphics.Canvas) = Unit
                }
            keys.forEach { memoryCache.set(coil3.memory.MemoryCache.Key(it), coil3.memory.MemoryCache.Value(placeholder)) }
            assertTrue("前置条件：所有尺寸的键都已进入内存缓存", keys.all { memoryCache.get(coil3.memory.MemoryCache.Key(it)) != null })

            ThumbnailCache.delete(app, entity)

            assertTrue("删除源文件后，各尺寸的缩略图内存缓存条目都必须被清掉", keys.none { memoryCache.get(coil3.memory.MemoryCache.Key(it)) != null })
        } finally {
            loader.shutdown()
            coil3.SingletonImageLoader.reset()
        }
    }

    @Test
    fun svgAndGifKeepCoilDecodersInsteadOfStaticJpeg() {
        val svg =
            FileEntity(
                relativePath = "test/a.svg",
                name = "a.svg",
                size = 100,
                category = CabinetManager.CAT_IMAGES,
                lastModified = 1L,
                isImage = true,
                extension = "svg",
                contentHash = null,
            )
        val gif = svg.copy(relativePath = "test/a.gif", name = "a.gif", extension = "gif")
        assertFalse("SVG 不能生成静态 JPEG", ImageThumbnailGenerator.isEligible(svg))
        assertFalse("GIF 动图保留给 Coil 动画解码器", ImageThumbnailGenerator.isEligible(gif))
        assertNull(ImageThumbnailGenerator.generate(context, svg))
        assertNull(ImageThumbnailGenerator.generate(context, gif))
    }

    @Test
    fun sourceWiringPinsPersistentThumbnailsAndNoIngestionDecodeStorm() {
        fun read(path: String) = File("src/main/java/com/dhhxfggg/pjm/$path").readText(Charsets.UTF_8)

        // 列表组件必须走 ImageThumbnailGenerator.ensure 取持久缩略图；直接 decode 原图的老路已去掉
        val fileThumb = read("ui/component/FileThumbnail.kt")
        assertTrue(
            "FileThumbnail 必须用 ImageThumbnailGenerator.ensure 取图片缩略图",
            fileThumb.contains("ImageThumbnailGenerator.ensure(context, fileEntity)"),
        )
        assertTrue(
            "FileThumbnail 加载图片前不得先 stat 不存在就立刻解码原图：应等缩略图解析完成",
            fileThumb.contains("ThumbState.Loading"),
        )

        // 后台同步必须也覆盖图片，否则旧库里的图永远没有持久缩略图
        val sync = read("domain/util/ThumbnailSyncManager.kt")
        assertTrue(
            "后台同步必须补齐图片缩略图（ImageThumbnailGenerator.generate）",
            sync.contains("ImageThumbnailGenerator.generate(context, entity)"),
        )

        // 入库时不得再把所有图片立刻重解码算感知指纹：那是大图内存飙高的另一半来源
        val ingest = read("domain/util/IngestionEngine.kt")
        assertFalse(
            "入库链路不得再调用 FingerprintWarmer.warm（感知指纹查重时按需计算）",
            ingest.contains("FingerprintWarmer.warm"),
        )
    }
}
