package com.dhhxfggg.pjm.domain.util

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import com.dhhxfggg.pjm.data.model.FileEntity
import java.io.File
import java.io.FileOutputStream

/**
 * 图片与视频缩略图的持久缓存。
 *
 * 实时解码视频帧的成本是解码图片的数十倍，因此首次生成后落盘为 JPEG，
 * 之后界面直接加载该小图；源文件不删除则缓存一直有效。
 *
 * ### 图片同样落盘，不再每次解码原图
 * 以前图片由 Coil 直接解码源文件且禁用磁盘缓存：几十 MP 的巨图每次冷启动/内存缓存淘汰后
 * 都要重新整张解码，慢且把 native 内存顶满。现在图片与视频共用同一套持久缩略图：
 * 首次展示/后台补齐时采样解码出小图写盘，之后列表只加载这张小 JPEG；源文件删除或替换时
 * 由 [delete] 与后台孤儿清扫清理，不会永久占空间。SVG 是矢量格式，仍交给 Coil 的矢量解码器。
 *
 * 目录布局：filesDir/thumbnails/<CacheKeys 生成的 128 位键>.jpg
 */
object ThumbnailCache {
    private const val TAG = "ThumbnailCache"
    private const val DIR_NAME = "thumbnails"
    internal const val MAX_WIDTH = 640

    /** 缩略图高度上限：超长图（长截图、拼接图）不能按原高度存，否则一张就几 MB（#84） */
    internal const val MAX_HEIGHT = 1600

    internal const val JPEG_QUALITY = 72

    /** 缩略图目录（公开给后台同步管理器做孤儿清理） */
    fun thumbDir(context: Context): File = File(context.filesDir, DIR_NAME).apply { if (!exists()) mkdirs() }

    /** 是否是可落盘缩略图的对象：视频，或可采样解码的栅格图片（SVG 是矢量图，不经过这里） */
    fun canGenerateThumbnail(entity: FileEntity): Boolean = FileUtils.isVideoFile(entity.name) || ImageThumbnailGenerator.isEligible(entity)

    /**
     * 缩略图文件名：基于 [CacheKeys] 的 128 位稳定键，键不变则文件名不变；供后台同步管理器比对
     */
    fun thumbName(entity: FileEntity): String = "${CacheKeys.of(entity)}.jpg"

    /** 缩略图文件对象（不保证存在） */
    fun thumbFile(
        context: Context,
        entity: FileEntity,
    ): File = File(thumbDir(context), thumbName(entity))

    /**
     * 缩略图是否已缓存。
     *
     * 用 `length() > 0` 一次 stat 判两件事：文件不存在时 `length()` 返回 0，
     * 空文件也是 0 —— 与「存在且非空」完全等价。
     * 写成 `exists() && length() > 0` 是两次 stat，而后台同步每轮要对全库视频判一遍，
     * 视频上千条时就是几千次多余的系统调用。
     */
    fun hasThumbnail(
        context: Context,
        entity: FileEntity,
    ): Boolean = thumbFile(context, entity).length() > 0

    /** 返回缓存的缩略图文件（存在时），否则 null */
    fun getThumbnailFile(
        context: Context,
        entity: FileEntity,
    ): File? = if (hasThumbnail(context, entity)) thumbFile(context, entity) else null

    /**
     * [FileThumbnail] 写入 Coil 内存缓存时用的键列表。
     *
     * 内存键不是源文件的绝对路径，而是 `CacheKeys.of(entity) + "@" + 解码尺寸`（尺寸见
     * [com.dhhxfggg.pjm.ui.component.thumbnailSizeFor] 以及列表小图用的 256）。
     * 以前删除时清的是 `MemoryCache.Key(absolutePath)`，对缩略图请求从未命中过，
     * 删掉的图片的小图会一直留在内存里直到被自然淘汰。
     */
    fun memoryCacheKeys(entity: FileEntity): List<String> {
        val base = CacheKeys.of(entity)
        return MEMORY_CACHE_SIZES.map { "$base@$it" }
    }

    /** FileThumbnail 的请求尺寸：512/320/160（网格）+ 256（列表等小图） */
    private val MEMORY_CACHE_SIZES = listOf(160, 256, 320, 512)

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
     * 原子写缩略图：先写同目录随机名临时文件，再 rename 到目标。
     *
     * 不能先 delete 目标再直接写：并发生成（后台同步与入库后立即生成）会互删互写，
     * 进程被杀还会留下被 hasThumbnail 当成有效缓存的截断 JPEG。
     */
    internal fun writeAtomic(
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
            if (!tmp.renameTo(target)) {
                if (target.exists() && !target.delete()) throw java.io.IOException("delete old thumbnail failed: $target")
                if (!tmp.renameTo(target)) throw java.io.IOException("rename thumbnail failed: $target")
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    /**
     * 回收 [candidate]；与 [owner] 是同一对象时跳过。
     *
     * scaleDown 在尺寸已满足时会原样返回入参，重复 recycle 会抛
     * 「trying to use a recycled bitmap」异常。
     */
    internal fun recycleIfDistinct(
        candidate: Bitmap?,
        owner: Bitmap?,
    ) {
        val bmp = candidate ?: return
        if (bmp === owner) return
        runCatching { bmp.recycle() }
    }

    /** 删除某个实体的缩略图（含 Coil 内存缓存里的各尺寸条目）；源文件删除时调用 */
    fun delete(
        context: Context,
        entity: FileEntity,
    ) {
        try {
            thumbFile(context, entity).delete()
        } catch (_: Exception) {
            PjmLogger.w(TAG, "删除缩略图文件失败: ${entity.relativePath}")
        }
        // 磁盘小图删了，Coil 内存缓存里同键的条目也要清：否则删除后仍能命中旧缩略图直到被淘汰。
        // 拿不到单例（未初始化/测试替身）时失败无妨：条目会随内存缓存正常淘汰。
        evictMemoryCache(context.applicationContext, entity)
    }

    /** 从 Coil 内存缓存逐出该实体各尺寸的缩略图条目；拿不到单例时静默跳过（条目会自然淘汰） */
    internal fun evictMemoryCache(
        context: Context,
        entity: FileEntity,
    ) {
        runCatching {
            val memoryCache = coil3.SingletonImageLoader.get(context.applicationContext).memoryCache ?: return@runCatching
            memoryCacheKeys(entity).forEach { memoryCache.remove(coil3.memory.MemoryCache.Key(it)) }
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
    internal fun scaleDown(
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
