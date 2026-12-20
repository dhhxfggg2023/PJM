package com.dhhxfggg.pjm.domain.util

import android.graphics.Bitmap

/**
 * 从一张**已经解码、已按 EXIF 旋转**的小图派生感知数据（dHash / 32×32 灰度 / 64 宽验证签名）。
 *
 * 抽成独立协作者是为了让缩略图生成与查重共用同一套计算，又不必让 ImageFingerprintCache 继续变长。
 * 它只做纯内存运算：不读原文件、不负责 recycle 传入的 Bitmap。
 */
internal object PerceptualDerivation {
    private const val TAG = "PerceptualDerivation"

    /** 验证签名宽度：与 ImageFingerprintCache.VERIFY_SIG_WIDTH 同口径 */
    const val VERIFY_SIG_WIDTH = 64

    private const val VERIFY_SIG_HEADER = 4
    private const val GRAY32_SIDE = 32

    /**
     * 计算三份感知数据。任一环节失败（含 OOM）返回 null，不抛出。
     *
     * @param rotated 已应用 EXIF 旋转的小图
     * @param originalWidth 原图宽（旋转前 bounds）
     * @param originalHeight 原图高（旋转前 bounds）
     */
    fun fromBitmap(
        rotated: Bitmap,
        originalWidth: Int,
        originalHeight: Int,
    ): ImageFingerprintCache.PerceptualData? =
        try {
            val dHash = CabinetManager.dHash64(rotated)
            val gray32 = squareGray(rotated, GRAY32_SIDE) ?: return null
            val verifySig = widthGray(rotated, VERIFY_SIG_WIDTH) ?: return null
            ImageFingerprintCache.PerceptualData(
                ImageFingerprint(dHash, originalWidth, originalHeight),
                gray32,
                verifySig,
            )
        } catch (e: Throwable) {
            PjmLogger.w(TAG, "派生感知数据失败: ${e.javaClass.simpleName}")
            null
        }

    private fun squareGray(
        bitmap: Bitmap,
        size: Int,
    ): ByteArray? =
        try {
            val scaled = Bitmap.createScaledBitmap(bitmap, size, size, true)
            try {
                grayOf(scaled)
            } finally {
                if (scaled != bitmap) scaled.recycle()
            }
        } catch (_: Throwable) {
            null
        }

    private fun widthGray(
        bitmap: Bitmap,
        width: Int,
    ): ByteArray? =
        try {
            val w = bitmap.width.coerceAtLeast(1)
            val h = (bitmap.height.toLong() * width / w).toInt().coerceIn(1, 1024)
            val scaled = Bitmap.createScaledBitmap(bitmap, width, h, true)
            try {
                val gray = grayOf(scaled) ?: return null
                ByteArray(VERIFY_SIG_HEADER + gray.size).also { out ->
                    out[0] = ((width shr 8) and 0xFF).toByte()
                    out[1] = (width and 0xFF).toByte()
                    out[2] = ((h shr 8) and 0xFF).toByte()
                    out[3] = (h and 0xFF).toByte()
                    gray.copyInto(out, VERIFY_SIG_HEADER)
                }
            } finally {
                if (scaled != bitmap) scaled.recycle()
            }
        } catch (_: Throwable) {
            null
        }

    private fun grayOf(bmp: Bitmap): ByteArray? {
        val w = bmp.width
        val h = bmp.height
        if (w <= 0 || h <= 0) return null
        val pixels = IntArray(w * h)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)
        val gray = ByteArray(w * h)
        for (i in pixels.indices) {
            val p = pixels[i]
            gray[i] = ((((p shr 16) and 0xFF) * 299 + ((p shr 8) and 0xFF) * 587 + (p and 0xFF) * 114) / 1000).toByte()
        }
        return gray
    }
}
