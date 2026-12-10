package com.dhhxfggg.pjm.domain.util

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * 把本地图片读成「适合发给模型」的字节。
 *
 * 图片要转 base64 塞进 JSON，体积会再涨三分之一；原图动辄几 MB，
 * 直接发会顶到服务端体积上限，而模型看图并不需要原始分辨率。
 * 这里按最长边采样解码、应用 EXIF 朝向、重编码成 JPEG，落在可控体积内。
 *
 * 聊天页选图与「AI 看资源柜图」工具共用这一份，避免两处各写一套缩图逻辑。
 */
object ImageBytes {
    /** 发给模型前把最长边缩到这个像素数以内 */
    private const val MAX_EDGE = 1568

    /** 重新编码的 JPEG 质量 */
    private const val JPEG_QUALITY = 88

    /**
     * 允许整块读进内存的原图上限。
     *
     * ### 为什么需要这个上限
     * 解码要用 [BitmapFactory.decodeByteArray]，它要求整段字节在内存里 ——
     * 也就是说不管最后缩到多小，原图都得先完整读一遍。
     * 资源柜里可能有几万张图、单张动辄几十 MB；一次看多张时
     * （`view_cabinet_image` 最多 5 张）这些原始字节会同时驻留，
     * 在内存紧张的机器上会直接 OOM，而用户看到的是「AI 看图失败」。
     *
     * 超过上限就明确拒绝，而不是硬读：宁可这一张看不了，
     * 也不要让整个进程陪着崩掉。上限按常见手机堆的个位数兆取。
     */
    private const val MAX_INPUT_BYTES = 24L * 1024 * 1024

    /** 读不到（文件被删/权限被撤/不是图片）时返回 null */
    fun forModel(file: File): ByteArray? {
        val bytes =
            runCatching {
                file.takeIf { it.isFile && it.length() <= MAX_INPUT_BYTES }?.readBytes()
            }.getOrNull() ?: return null
        return shrink(bytes)
    }

    /** 对已有字节缩图；解码失败时原样返回（缩小是优化，不该让图发不出去） */
    fun shrink(raw: ByteArray): ByteArray = runCatching { shrinkInternal(raw) }.getOrDefault(raw)

    private fun shrinkInternal(raw: ByteArray): ByteArray {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        if (longest <= 0 || longest <= MAX_EDGE) return raw
        var sample = 1
        while (longest / (sample * 2) >= MAX_EDGE) sample *= 2
        val decoded =
            BitmapFactory.decodeByteArray(
                raw,
                0,
                raw.size,
                BitmapFactory.Options().apply { inSampleSize = sample },
            ) ?: return raw
        val oriented = applyExif(decoded, raw)
        val scaled =
            if (maxOf(oriented.width, oriented.height) > MAX_EDGE) {
                val ratio = MAX_EDGE.toFloat() / maxOf(oriented.width, oriented.height)
                Bitmap
                    .createScaledBitmap(
                        oriented,
                        (oriented.width * ratio).toInt().coerceAtLeast(1),
                        (oriented.height * ratio).toInt().coerceAtLeast(1),
                        true,
                    ).also { if (oriented !== decoded) oriented.recycle() }
            } else {
                oriented
            }
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
        if (scaled !== decoded) scaled.recycle()
        decoded.recycle()
        return out.toByteArray()
    }

    /** 按 EXIF orientation 旋转；读不到方向时原样返回 */
    private fun applyExif(
        bmp: Bitmap,
        raw: ByteArray,
    ): Bitmap =
        runCatching {
            val exif = ExifInterface(java.io.ByteArrayInputStream(raw))
            val rotation =
                when (
                    exif.getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL,
                    )
                ) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            if (rotation == 0f) {
                bmp
            } else {
                val matrix = android.graphics.Matrix().apply { postRotate(rotation) }
                Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true).also {
                    if (it !== bmp) bmp.recycle()
                }
            }
        }.getOrDefault(bmp)
}
