package com.dhhxfggg.pjm.domain.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import com.dhhxfggg.pjm.data.model.FileEntity
import java.io.File
import java.io.FileOutputStream

/**
 * 视频与图片缩略图的持久缓存。
 *
 * 实时解码视频帧的成本是解码图片的数十倍，因此首次生成后落盘为 JPEG，
 * 之后界面直接加载该小图；源文件不删除则缓存一直有效。
 *
 * 目录布局：filesDir/thumbnails/<CacheKeys 生成的 128 位键>.jpg
 */
object ThumbnailCache {
    private const val DIR_NAME = "thumbnails"
    private const val MAX_WIDTH = 640

    /** 缩略图高度上限：超长图（长截图、拼接图）不能按原高度存，否则一张就几 MB（#84） */
    private const val MAX_HEIGHT = 1600

    private const val JPEG_QUALITY = 72

    /** 缩略图目录（公开给后台同步管理器做孤儿清理） */
    fun thumbDir(context: Context): File = File(context.filesDir, DIR_NAME).apply { if (!exists()) mkdirs() }

    /**
     * 缩略图文件名：基于 [CacheKeys] 的 128 位稳定键，键不变则文件名不变；供后台同步管理器比对
     */
    fun thumbName(entity: FileEntity): String = "${CacheKeys.of(entity)}.jpg"

    /** 缩略图文件对象（不保证存在） */
    fun thumbFile(
        context: Context,
        entity: FileEntity,
    ): File = File(thumbDir(context), thumbName(entity))

    /** 缩略图是否已缓存 */
    fun hasThumbnail(
        context: Context,
        entity: FileEntity,
    ): Boolean {
        val f = thumbFile(context, entity)
        return f.exists() && f.length() > 0
    }

    /** 返回缓存的缩略图文件（存在时），否则 null */
    fun getThumbnailFile(
        context: Context,
        entity: FileEntity,
    ): File? = if (hasThumbnail(context, entity)) thumbFile(context, entity) else null

    /**
     * 用 MediaMetadataRetriever 取视频一帧生成缩略图并写盘。
     *
     * @return 生成的缩略图文件；失败返回 null
     */
    fun generateVideoThumbnail(
        context: Context,
        entity: FileEntity,
    ): File? {
        val source = CabinetManager.getFileFromEntity(context, entity)
        if (!source.exists() || !FileUtils.isVideoFile(entity.name)) return null

        val output = thumbFile(context, entity)

        val retriever = MediaMetadataRetriever()
        var frame: Bitmap? = null
        var scaled: Bitmap? = null
        return try {
            retriever.setDataSource(source.absolutePath)
            // 取 1 秒处的关键帧（首帧常为黑屏），取不到再退化为任意帧
            frame =
                retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: retriever.frameAtTime
                    ?: return null

            scaled = scaleDown(frame, MAX_WIDTH)
            writeAtomic(output) { fos ->
                scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, fos)
            }
            output
        } catch (_: Throwable) {
            // 必须捕获 Throwable 而非 Exception：4K 帧约 33MB，并发解码极易抛 OutOfMemoryError，
            // 它是 Error，漏掉会冒泡到 applicationScope 直接崩溃进程。
            // 原子写保证失败时不会破坏已有的有效缩略图，因此这里不删除目标文件。
            null
        } finally {
            // 显式回收中间 Bitmap：不回收时每批 40 个 4K 视频缩略图会持续堆积数十 MB 原生内存
            recycleIfDistinct(scaled, frame)
            frame?.let { runCatching { it.recycle() } }
            try {
                retriever.release()
            } catch (_: Throwable) {
            }
        }
    }

    /**
     * 用 BitmapFactory 采样解码图片生成缩略图并写盘，避免每次浏览都全尺寸解码。
     *
     * @return 生成的缩略图文件；失败返回 null
     */
    fun generateImageThumbnail(
        context: Context,
        entity: FileEntity,
    ): File? {
        val source = CabinetManager.getFileFromEntity(context, entity)
        if (!source.exists() || !FileUtils.isImageFile(entity.name)) return null

        val output = thumbFile(context, entity)

        var bmp: Bitmap? = null
        var scaled: Bitmap? = null
        return try {
            // 先读边界算出 inSampleSize，避免全尺寸解码
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(source.absolutePath, bounds)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= MAX_WIDTH && bounds.outWidth > 0) sample *= 2
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
            bmp = BitmapFactory.decodeFile(source.absolutePath, decodeOpts) ?: return null
            scaled = scaleDown(bmp, MAX_WIDTH)
            writeAtomic(output) { fos ->
                scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, fos)
            }
            output
        } catch (_: Throwable) {
            null
        } finally {
            recycleIfDistinct(scaled, bmp)
            bmp?.let { runCatching { it.recycle() } }
        }
    }

    /**
     * 原子写缩略图：先写同目录随机名临时文件，再 rename 到目标。
     *
     * 不能先 delete 目标再直接写：并发生成（后台同步与入库后立即生成）会互删互写，
     * 进程被杀还会留下被 hasThumbnail 当成有效缓存的截断 JPEG。
     */
    private fun writeAtomic(
        target: File,
        write: (java.io.OutputStream) -> Unit,
    ) {
        val parent = target.parentFile ?: return
        if (!parent.exists()) parent.mkdirs()
        val tmp =
            File(
                parent,
                target.name + "." +
                    java.util.UUID
                        .randomUUID()
                        .toString()
                        .take(8) + ".tmp",
            )
        try {
            FileOutputStream(tmp).use { fos ->
                write(fos)
                fos.flush()
                fos.fd.sync()
            }
            if (!tmp.renameTo(target)) throw java.io.IOException("rename thumbnail failed: $target")
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    /** 把现成的 Bitmap 写为缩略图文件，供预生成使用 */
    fun writeThumbnail(
        context: Context,
        entity: FileEntity,
        bitmap: Bitmap,
    ): File? {
        val output = thumbFile(context, entity)
        var scaled: Bitmap? = null
        return try {
            scaled = scaleDown(bitmap, MAX_WIDTH)
            // 与另外两条生成路径统一走原子写：直接写目标会与并发生成互踩，
            // 中途被杀还会留下被 hasThumbnail 当成有效缓存的截断 JPEG。
            writeAtomic(output) { fos -> scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, fos) }
            output
        } catch (_: Throwable) {
            // 不删 output：可能是别的写入者刚原子替换好的有效文件。writeAtomic 自己会清临时文件。
            null
        } finally {
            // 只回收自己新建的那张，入参 bitmap 的归属权在调用方
            recycleIfDistinct(scaled, bitmap)
        }
    }

    /**
     * 回收 [candidate]；与 [owner] 是同一对象时跳过。
     *
     * scaleDown 在尺寸已满足时会原样返回入参，重复 recycle 会抛
     * 「trying to use a recycled bitmap」异常。
     */
    private fun recycleIfDistinct(
        candidate: Bitmap?,
        owner: Bitmap?,
    ) {
        val bmp = candidate ?: return
        if (bmp === owner) return
        runCatching { bmp.recycle() }
    }

    /** 删除某个实体的缩略图；源文件删除时调用 */
    fun delete(
        context: Context,
        entity: FileEntity,
    ) {
        try {
            thumbFile(context, entity).delete()
        } catch (_: Exception) {
        }
    }

    /** 清空整个缩略图缓存 */
    fun clearAll(context: Context) {
        try {
            thumbDir(context).listFiles()?.forEach { it.delete() }
        } catch (_: Exception) {
        }
    }

    /**
     * 等比缩放，且**宽高都要受限**。
     *
     * 只按宽度缩放是不行的：一张 640×20000 的超长图（长截图、拼接图）
     * 宽度已经达标就直接原样返回，高度一点没降 ——
     * 缩略图文件仍是 20000 像素高，几 MB 一张，列表滚动时解码它直接 OOM（#84）。
     */
    private fun scaleDown(
        bmp: Bitmap,
        maxWidth: Int,
        maxHeight: Int = MAX_HEIGHT,
    ): Bitmap {
        if (bmp.width <= maxWidth && bmp.height <= maxHeight) return bmp
        // 两边都要满足时，取更小的缩放比
        val ratio =
            minOf(
                maxWidth.toFloat() / bmp.width.coerceAtLeast(1),
                maxHeight.toFloat() / bmp.height.coerceAtLeast(1),
            ).coerceAtMost(1f)
        val w = (bmp.width * ratio).toInt().coerceAtLeast(1)
        val h = (bmp.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bmp, w, h, true)
    }
}
