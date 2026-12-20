package com.dhhxfggg.pjm

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.ImageFingerprintCache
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
 * 缩略图生成时顺手派生感知数据（dHash / 32×32 灰度 / 64 宽验证签名）的回归测试。
 *
 * 目标：图片缩略图与指纹在同一次解码里完成，查重时命中缓存，不再为同一张图重开原图解码。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ThumbnailFingerprintDerivationTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        ThumbnailCache.thumbDir(context).listFiles()?.forEach { it.delete() }
        ImageFingerprintCache.fingerprintDir(context).listFiles()?.forEach { it.delete() }
    }

    private fun makeEntity(
        name: String,
        width: Int = 480,
        height: Int = 360,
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
    fun generatingThumbnailAlsoPersistsCompletePerceptualData() {
        val entity = makeEntity("derive.png")
        assertFalse("前置条件：尚无指纹", ImageFingerprintCache.hasFingerprint(context, entity))
        assertNotNull(ImageThumbnailGenerator.generate(context, entity))
        assertTrue("缩略图生成后指纹必须落盘", ImageFingerprintCache.hasFingerprint(context, entity))
        assertTrue("32×32 灰度必须落盘", ImageFingerprintCache.hasGray32(context, entity))
        assertTrue("64 宽验证签名必须落盘", ImageFingerprintCache.hasVerifySignature(context, entity))
        val fp = ImageFingerprintCache.getFingerprint(context, entity)
        assertNotNull(fp)
        assertEquals("指纹宽高取原始分辨率（旋转前 bounds）", 480, fp!!.width)
        assertEquals(360, fp.height)
        assertEquals("dHash 必须是 64 位", 64, fp.dHash.length)
        // 与查重路径直接对原图计算的结果一致（允许 JPEG 重压缩带来的微小差异：dHash 位串至少应高度接近）
        val direct = ImageFingerprintCache.computeBundle(context, entity)
        assertNotNull(direct)
        val same = fp.dHash.zip(direct!!.fingerprint.dHash).count { it.first == it.second }
        // JPEG 重压缩会让少量 dHash 位翻转；汉明距离 <= 12 远低于查重索引 MAX_DISTANCE(15) 的召回上限。
        assertTrue("缩略图派生的 dHash 应与直接计算基本一致（相同位数=$same/64）", same >= 52)
        assertEquals("原始分辨率一致", direct.fingerprint.width, fp.width)
        assertEquals(direct.fingerprint.height, fp.height)
    }

    @Test
    fun existingThumbnailWithoutFingerprintCanBeBackfilledFromCachedJpeg() {
        val entity = makeEntity("legacy.png")
        // 模拟旧版本：只有缩略图，没有感知数据
        assertNotNull(ImageThumbnailGenerator.generate(context, entity))
        ImageFingerprintCache.delete(context, entity)
        assertFalse(ImageFingerprintCache.hasFingerprint(context, entity))
        // 把原图移走，证明回填读的是落盘小图而不是重新解码原图
        val source = CabinetManager.getFileFromEntity(context, entity)
        val backup = File(context.cacheDir, "legacy-source-backup.png")
        assertTrue(source.renameTo(backup))
        try {
            val data = ImageThumbnailGenerator.ensureFingerprintFromCachedThumbnail(context, entity)
            assertNotNull("应能从已落盘缩略图回填感知数据", data)
            assertTrue(ImageFingerprintCache.hasFingerprint(context, entity))
            assertTrue(ImageFingerprintCache.hasGray32(context, entity))
            assertTrue(ImageFingerprintCache.hasVerifySignature(context, entity))
            assertNull("已完整时再次调用不重复计算", ImageThumbnailGenerator.ensureFingerprintFromCachedThumbnail(context, entity))
        } finally {
            source.delete()
            backup.renameTo(source)
        }
    }

    @Test
    fun wiringPinsDerivationAndBackfill() {
        fun read(path: String) = File("src/main/java/com/dhhxfggg/pjm/$path").readText(Charsets.UTF_8)
        val gen = read("domain/util/ImageThumbnailGenerator.kt")
        assertTrue("缩略图生成必须顺手派生感知数据", gen.contains("PerceptualDerivation.fromBitmap(rotated, bounds.outWidth, bounds.outHeight)"))
        assertTrue("缩略图成功落盘后写入感知缓存", gen.contains("ImageFingerprintCache.saveBundle(appContext, entity, perceptual)"))
        val sync = read("domain/util/ThumbnailSyncManager.kt")
        assertTrue("后台同步必须补齐缺失指纹", sync.contains("backfillMissingFingerprints(images)"))
        assertTrue("回填必须读已落盘缩略图", sync.contains("ensureFingerprintFromCachedThumbnail(context, e)"))
    }
}
