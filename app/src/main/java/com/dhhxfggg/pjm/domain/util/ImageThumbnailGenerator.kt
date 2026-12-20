package com.dhhxfggg.pjm.domain.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import com.dhhxfggg.pjm.data.model.FileEntity
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * 图片缩略图的**按需生成**：采样解码到小尺寸 JPEG 并写入 [ThumbnailCache] 管理的持久目录。
 *
 * ### 为什么不再交给 Coil 直接解码原图
 * 列表里的图片以前由 Coil 从原文件直接解码（且禁用了磁盘缓存）：几十 MP 的巨图每次冷启动、
 * 每次内存缓存被淘汰都要整张重新解码，慢且把 native 内存顶到 465MB。这里把「首次解码」
 * 收敛成一次小图生成，之后列表只读那张 640px 宽的 JPEG，和视频缩略图的语义一致。
 *
 * ### 并发的两处限制
 * 1. 同一张图可能同时被界面按需生成与后台补齐命中：按缓存键加锁，第二个进入者等第一个写完
 *    后直接命中，不重复解码。
 * 2. 巨图解码同时占用 native 内存：全局最多 [PERMITS] 张同时解码，且必须先拿按图锁再拿许可，
 *    避免两个顺序相反时互相等待。
 */
internal object ImageThumbnailGenerator {
    private const val TAG = "ImageThumbnailGenerator"

    /** 全局同时解码上限：与指纹/缩略图抢占内存时留出余量 */
    private const val PERMITS = 2

    private val permits = Semaphore(PERMITS, true)

    /** 按缓存键复用的锁对象，避免同一张图被界面与后台同时重复解码 */
    private val keyLocks = ConcurrentHashMap<String, ReentrantLock>()

    /**
     * 是否是可采样解码的静态栅格图片。
     *
     * SVG 是矢量图、GIF 可含多帧动画，两者保留给 Coil 的矢量/动画解码器；
     * 其余图片落成静态 JPEG 缩略图，与原列表只展示一帧的视觉一致。
     */
    fun isEligible(entity: FileEntity): Boolean {
        val ext = FileUtils.getFileExtension(entity.name)
        return FileUtils.isImageFile(entity.name) && ext != "svg" && ext != "gif"
    }

    /**
     * 取图片的持久缩略图：已有直接返回，没有就按需生成。
     *
     * @return 缩略图文件；生成不出（损坏、不支持的格式、OOM）返回 null，调用方应回退加载原图
     */
    fun ensure(
        context: Context,
        entity: FileEntity,
    ): File? {
        val appContext = context.applicationContext
        val cached = ThumbnailCache.getThumbnailFile(appContext, entity)
        if (cached != null) return cached
        return generate(appContext, entity)
    }

    /**
     * 采样解码并落盘。
     *
     * 先用 `inSampleSize` 把长边降到目标约 2 倍以内，再按 [ThumbnailCache.MAX_WIDTH] /
     * [ThumbnailCache.MAX_HEIGHT] 等比缩小：既不会把整张原图解进内存，也不会采样过头导致糊。
     */
    fun generate(
        context: Context,
        entity: FileEntity,
    ): File? {
        val appContext = context.applicationContext
        if (!isEligible(entity)) return null
        val source = CabinetManager.getFileFromEntity(appContext, entity)
        if (!source.exists()) return null
        val output = ThumbnailCache.thumbFile(appContext, entity)
        // 外层快路径：已有成品直接命中，不参与加锁
        if (output.length() > 0) return output
        val lock = keyLocks.computeIfAbsent(output.name) { ReentrantLock() }
        lock.withLock {
            if (output.length() > 0) return output
            permits.acquireUninterruptibly()
            var raw: Bitmap? = null
            var oriented: Bitmap? = null
            var scaled: Bitmap? = null
            return try {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(source.absolutePath, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= ThumbnailCache.MAX_WIDTH ||
                    bounds.outHeight / (sample * 2) >= ThumbnailCache.MAX_HEIGHT
                ) {
                    sample *= 2
                }
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                val decoded = BitmapFactory.decodeFile(source.absolutePath, opts) ?: return null
                raw = decoded
                val rotated = applyExifOrientation(decoded, source.absolutePath)
                oriented = rotated
                // 同一张已解码的小图顺手派生感知数据（dHash / 32×32 灰度 / 64 宽签名）：
                // 查重时直接命中缓存，不必为同一张图再打开原文件解码一次。
                // 宽高取未旋转的原始 bounds，与 ImageFingerprintCache.computeBundle 口径一致。
                val perceptual =
                    if (ImageFingerprintCache.hasFingerprint(appContext, entity) &&
                        ImageFingerprintCache.hasGray32(appContext, entity) &&
                        ImageFingerprintCache.hasVerifySignature(appContext, entity)
                    ) {
                        null
                    } else {
                        PerceptualDerivation.fromBitmap(rotated, bounds.outWidth, bounds.outHeight)
                    }
                val small = ThumbnailCache.scaleDown(rotated, ThumbnailCache.MAX_WIDTH)
                scaled = small
                ThumbnailCache.writeAtomic(output) { fos ->
                    small.compress(Bitmap.CompressFormat.JPEG, ThumbnailCache.JPEG_QUALITY, fos)
                }
                if (output.length() > 0 && perceptual != null) {
                    // 缩略图成功落盘后再写感知缓存；派生失败不影响缩略图本身。
                    ImageFingerprintCache.saveBundle(appContext, entity, perceptual)
                }
                output.takeIf { it.length() > 0 }
            } catch (e: Throwable) {
                // 捕获 Throwable 含 OutOfMemoryError：单张巨图失败只回退这一张，不能带走后台作用域；
                // 失败不落半成品：writeAtomic 失败会清理临时文件，界面回退加载原图。
                PjmLogger.w(TAG, "图片缩略图生成失败: ${entity.relativePath} (${e.javaClass.simpleName})")
                null
            } finally {
                ThumbnailCache.recycleIfDistinct(scaled, oriented)
                ThumbnailCache.recycleIfDistinct(oriented, raw)
                val first = raw
                if (first != null && !first.isRecycled) runCatching { first.recycle() }
                permits.release()
            }
        }
    }

    /**
     * 旧库/历史图片：已有落盘缩略图但缺感知数据时，从那张小 JPEG 解码并派生（不重开原图）。
     *
     * 与 [generate] 共用同一套按图锁与解码许可：同一张图不会被界面/后台并发解码两次。
     * 感知数据已完整时直接返回 null（无需补齐）。
     */
    fun ensureFingerprintFromCachedThumbnail(
        context: Context,
        entity: FileEntity,
    ): ImageFingerprintCache.PerceptualData? {
        val appContext = context.applicationContext
        if (!isEligible(entity)) return null
        if (ImageFingerprintCache.hasFingerprint(appContext, entity) &&
            ImageFingerprintCache.hasGray32(appContext, entity) &&
            ImageFingerprintCache.hasVerifySignature(appContext, entity)
        ) {
            return null
        }
        val thumb = ThumbnailCache.getThumbnailFile(appContext, entity) ?: return null
        // 与 generate 用同一把按图锁：界面正在生成缩略图时，回填等它写完再读那张小图。
        val lock = keyLocks.computeIfAbsent(ThumbnailCache.thumbFile(appContext, entity).name) { ReentrantLock() }
        return lock.withLock {
            if (ImageFingerprintCache.hasFingerprint(appContext, entity) &&
                ImageFingerprintCache.hasGray32(appContext, entity) &&
                ImageFingerprintCache.hasVerifySignature(appContext, entity)
            ) {
                return@withLock null
            }
            permits.acquireUninterruptibly()
            var bmp: Bitmap? = null
            try {
                // 小 JPEG 已经应用过 EXIF 旋转、宽高都在 640×1600 内；按原样解码。
                // 旋转前原始分辨率优先取原图文件头 bounds（与 computeBundle 的指纹宽高口径一致）；
                // 原图已不在时退回小图尺寸（仅旋转过的图片宽高可能互换，孤儿图不影响查重主流程）。
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                val source = CabinetManager.getFileFromEntity(appContext, entity)
                if (source.exists()) BitmapFactory.decodeFile(source.absolutePath, bounds)
                bmp = BitmapFactory.decodeFile(thumb.absolutePath) ?: return@withLock null
                val ow = bounds.outWidth.takeIf { it > 0 } ?: bmp.width
                val oh = bounds.outHeight.takeIf { it > 0 } ?: bmp.height
                val data = PerceptualDerivation.fromBitmap(bmp, ow, oh) ?: return@withLock null
                ImageFingerprintCache.saveBundle(appContext, entity, data)
                data
            } catch (_: Throwable) {
                null
            } finally {
                bmp?.let { runCatching { it.recycle() } }
                permits.release()
            }
        }
    }

    /** 按 EXIF orientation 旋转，避免手机竖拍照片在列表里横着显示；与原指纹解码的口径一致 */
    private fun applyExifOrientation(
        bmp: Bitmap,
        path: String,
    ): Bitmap {
        val orientation =
            try {
                ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } catch (_: Exception) {
                ExifInterface.ORIENTATION_NORMAL
            }
        val degrees =
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> return bmp
            }
        return try {
            val matrix = Matrix().apply { postRotate(degrees) }
            val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true)
            if (rotated != bmp) bmp.recycle()
            rotated
        } catch (_: Throwable) {
            bmp
        }
    }
}
