package com.dhhxfggg.pjm.ui.component

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 音频元数据与内嵌封面。
 *
 * 封面在这里一并取出：MediaMetadataRetriever 解析一次就能同时拿到元数据与封面，
 * 分两次调用等于把同一个文件解析两遍。
 *
 * @param durationMs 时长，解析失败时为 0
 * @param artwork 已按解码采样缩小过的封面位图，没有内嵌封面时为 null
 */
data class AudioInfo(
    val title: String?,
    val artist: String?,
    val album: String?,
    val durationMs: Long,
    val artwork: Bitmap?,
)

private fun readAudioInfo(file: File): AudioInfo? {
    if (file.length() <= 0L) return null
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(file.absolutePath)
        val artwork =
            retriever.embeddedPicture?.let { bytes ->
                runCatching {
                    // 内嵌封面常见 3000×3000 以上（ARGB_8888 约 36MB），全尺寸解码会触发大块分配
                    // 与 GC 抖动。先只读边界算出采样率，再按不超过约 1024 边长解码。
                    // 解码失败由外层 runCatching 兜住，界面上表现为没有封面。
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    val longest = maxOf(bounds.outWidth, bounds.outHeight)
                    var sample = 1
                    while (longest > 0 && longest / (sample * 2) >= 1024) sample *= 2
                    BitmapFactory.decodeByteArray(
                        bytes,
                        0,
                        bytes.size,
                        BitmapFactory.Options().apply { inSampleSize = sample },
                    )
                }.getOrNull()
            }
        AudioInfo(
            title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE),
            artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST),
            album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM),
            durationMs =
                retriever
                    .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull() ?: 0L,
            artwork = artwork,
        )
    } catch (_: Exception) {
        null
    } finally {
        runCatching { retriever.release() }
    }
}

/**
 * 异步读取音频的标题、艺术家、专辑、时长与内嵌封面。
 *
 * 解析放在 IO 线程：一首 flac 的元数据有几百 KB，留在主线程会让打开播放页明显卡顿。
 * 返回 null 表示文件不可读或不是可解析的音频容器。
 *
 * @param file 音频文件；路径或长度变化会触发重新解析
 */
@Composable
fun rememberAudioInfo(file: File): AudioInfo? {
    val info by
        produceState<AudioInfo?>(initialValue = null, file.absolutePath, file.length()) {
            value = withContext(Dispatchers.IO) { readAudioInfo(file) }
        }
    return info
}
