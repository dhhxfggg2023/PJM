package com.dhhxfggg.pjm

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.util.ImageBytes
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * 「小图 + EXIF 朝向」这条缝的回归测试。
 *
 * 原来的缩图函数在最长边不超过 1568 时**原样返回**，EXIF 旋转只在缩图分支里做 ——
 * 于是手机竖拍的照片（往往只有一两千像素）以横躺的样子发给模型，
 * 而类文档写的是「应用 EXIF 朝向」。这条测试钉住「不缩尺寸也要摆正」。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ImageBytesExifTest {
    private fun jpegWithOrientation(orientation: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(120, 80, Bitmap.Config.ARGB_8888)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 100, out)
        bitmap.recycle()
        val cacheDir = ApplicationProvider.getApplicationContext<android.content.Context>().cacheDir
        val file = File(cacheDir, "exif-$orientation.jpg")
        file.writeBytes(out.toByteArray())
        val exif = ExifInterface(file.absolutePath)
        exif.setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
        exif.saveAttributes()
        return file.readBytes()
    }

    private fun boundsOf(bytes: ByteArray): Pair<Int, Int> {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        return options.outWidth to options.outHeight
    }

    @Test
    fun smallImageWithExifRotationIsUprighted() {
        val raw = jpegWithOrientation(ExifInterface.ORIENTATION_ROTATE_90)
        assertEquals("源图必须是横的（120x80）", 120 to 80, boundsOf(raw))

        val sent = ImageBytes.shrink(raw)

        // 摆正后应当变成竖的：宽高互换
        assertEquals("发给模型的图必须已经按 EXIF 摆正", 80 to 120, boundsOf(sent))
    }

    @Test
    fun smallImageWithoutExifIsPassedThroughByteForByte() {
        val raw = jpegWithOrientation(ExifInterface.ORIENTATION_NORMAL)
        val sent = ImageBytes.shrink(raw)
        // 不需要旋转也不超尺寸时不重编码：重编码只会白白损失画质、增大体积
        assertArrayEquals(raw, sent)
    }
}
