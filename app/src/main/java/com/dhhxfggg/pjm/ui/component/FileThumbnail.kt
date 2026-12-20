package com.dhhxfggg.pjm.ui.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.video.VideoFrameDecoder
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.CacheKeys
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.domain.util.ImageThumbnailGenerator
import com.dhhxfggg.pjm.domain.util.ThumbnailCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 统一缩略图解码尺寸：网格列数少（卡片大）用高分辨率，列数多（卡片小）用低分辨率。
 *
 * FileCard 与 SelectableFileCard 必须共用此函数，确保切换视图模式时
 * Coil 内存/磁盘缓存 key 一致、能互相命中。
 */
internal fun thumbnailSizeFor(gridSpanCount: Int): Int =
    when (gridSpanCount) {
        1, 2 -> 512
        3, 4 -> 320
        else -> 160
    }

/**
 * 文件缩略图层，由 [FileCard] 与 [SelectableFileCard] 共用。
 *
 * 加载优先级：
 *  1. 图片/视频持久化缩略图 jpg（ThumbnailCache）→ Coil 解码小图，秒开；
 *     图片缺失时在 IO 线程按需采样生成（并发受限），视频由后台补齐。
 *  2. 缩略图尚未生成或生成不出（如 SVG）时才回退加载原文件；
 *     视频原文件走 VideoFrameDecoder 抽帧，仅作兜底。
 *
 * 以前图片直接加载原文件且禁用磁盘缓存，每次冷启动/内存淘汰都要重新解码几十 MP 的巨图；
 * 现在图片也和视频一样只加载持久化的小图。
 *
 * 非图片/视频（文档、压缩包、apk 等）不绘制缩略图层，由外层图标兜底。
 * 内存管理：不接受已解码的 Bitmap，统一由 Coil 的缓存按需加载，
 * 避免上层强引用 Bitmap 导致 OOM。
 */
@Composable
internal fun FileThumbnail(
    fileEntity: FileEntity,
    size: Int,
    crossfade: Boolean,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
) {
    if (!fileEntity.isImage && !FileUtils.isVideoFile(fileEntity.name)) return

    val context = LocalContext.current
    val file =
        remember(fileEntity.relativePath) {
            CabinetManager.getFileFromEntity(context, fileEntity)
        }
    // 不在组合期 stat 文件：资源柜目录里几万个文件，FUSE 上一次 stat 可能要几毫秒，
    // 滚动时每个新项都做一次会拖慢主线程。文件缺失时 Coil 走 error 分支，
    // 露出卡片底色即可。

    // 先查持久化缩略图，图片缺失时在 IO 线程按需采样生成。
    // 解析缩略图路径要 stat，不能在组合期做成同步 IO —— 挪到 IO 线程异步取。
    // Loading 期间不发起原图请求：否则首次展示会先把几十 MP 的原图完整解码一遍，
    // 白白占内存又拖慢首帧（这正是之前图片慢、native 内存飙高的原因）。
    val thumbState by
        // key 必须包含 size/lastModified：同一路径的实体被替换（重建索引、同步改写）后
        // 只按 relativePath 记 key 会继续显示旧的持久缩略图。
        produceState<ThumbState>(initialValue = ThumbState.Loading, fileEntity.relativePath, fileEntity.size, fileEntity.lastModified) {
            value =
                withContext(Dispatchers.IO) {
                    if (FileUtils.isVideoFile(fileEntity.name)) {
                        ThumbnailCache.getThumbnailFile(context, fileEntity).let { ThumbState.Ready(it) }
                    } else if (ImageThumbnailGenerator.isEligible(fileEntity)) {
                        ThumbState.Ready(ImageThumbnailGenerator.ensure(context, fileEntity))
                    } else {
                        ThumbState.Ready(null)
                    }
                }
        }
    val diskThumb = (thumbState as? ThumbState.Ready)?.file
    if (thumbState is ThumbState.Loading) return
    val cacheKey =
        remember(fileEntity.relativePath, fileEntity.size, fileEntity.lastModified) {
            CacheKeys.of(fileEntity)
        }

    // 请求只构建一次：每次重组都 new 一个 Builder 会反复分配对象，也让 Coil 更容易重新发起加载
    val thumbPath = diskThumb?.absolutePath
    val request =
        remember(file.absolutePath, size, crossfade, thumbPath, cacheKey) {
            ImageRequest
                .Builder(context)
                .size(size)
                // 自建内存缓存键时必须带上尺寸：默认键本就含 size，覆盖后若丢掉，
                // 160px 的解码结果会被 512px 的请求命中，网格从 6 列切回 2 列时整片发虚。
                .memoryCacheKey(cacheKey + "@" + size)
                .crossfade(crossfade)
                // 文件本来就在本地，再整份复制进 Coil 磁盘缓存等于双倍 IO：
                // 每张新缩略图都要「读整个 JPEG + 写整个 JPEG」，缓存还会不停淘汰重写。
                // 直接解码源文件，同会话复用交给内存缓存。
                .diskCachePolicy(CachePolicy.DISABLED)
                .apply {
                    if (thumbPath != null) {
                        // 持久化缩略图是小文件，直接加载；
                        // 不写 diskCacheKey，避免缩略图重建后命中旧缓存
                        data(thumbPath)
                    } else {
                        data(file.absolutePath)
                        // 不再设 diskCacheKey（#195）：
                        // 上面已经把 diskCachePolicy 设成 DISABLED，
                        // 这时 diskCacheKey 完全无效 —— 留着会让人以为缩略图进了磁盘缓存。
                        if (FileUtils.isVideoFile(fileEntity.name)) {
                            decoderFactory(VideoFrameDecoder.Factory())
                        }
                    }
                }.build()
        }

    AsyncImage(
        model = request,
        contentDescription = null,
        modifier = modifier,
        contentScale = contentScale,
    )
}

/** 缩略图解析状态：Loading 期间不请求原图；Ready(null) 表示生成不出，回退加载原文件 */
private sealed interface ThumbState {
    data object Loading : ThumbState

    data class Ready(
        val file: File?,
    ) : ThumbState
}
