package com.dhhxfggg.pjm.domain.util

import android.content.Context
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import java.util.ArrayDeque

/**
 * 发现页 ExoPlayer 复用池。
 *
 * 列表内每个视频都各自创建 ExoPlayer（含 MediaCodec 硬解）时，滑动会反复创建与销毁播放器，
 * 既卡顿又耗电。池化后最多保留 [POOL_SIZE] 个实例，滚动时借还复用，避免反复初始化编解码器。
 *
 * 同一时刻只有当前激活项使用播放器（其余显示缩略图），池容量即激活上限。
 */
object DiscoveryPlayerPool {
    private const val POOL_SIZE = 2

    private const val TAG = "DiscoveryPlayerPool"

    private val pool = ArrayDeque<ExoPlayer>()
    private val inUse = mutableSetOf<ExoPlayer>()

    /**
     * 借出一个播放器：池中有空闲则复用，否则新建。
     *
     * 必须用 `applicationContext` 构建：调用方传入的是 Activity Context，而 ExoPlayer 的
     * `DefaultRenderersFactory` → `MediaCodecVideoRenderer` 会长期持有它；池又是进程级单例、
     * 从不销毁，每次 Activity 重建都会永久泄漏一个实例。
     */
    @Synchronized
    fun acquire(context: Context): ExoPlayer {
        val appContext = context.applicationContext ?: context
        val player =
            pool.pollFirst()
                ?: ExoPlayer.Builder(appContext).build().apply {
                    volume = AudioSettings.appVolume(appContext)
                    // 发现页要「播完自动连播下一项」：必须关掉单曲循环，否则永远不会回调 STATE_ENDED
                    repeatMode = Player.REPEAT_MODE_OFF
                    setAudioAttributes(
                        AudioAttributes
                            .Builder()
                            .setUsage(C.USAGE_MEDIA)
                            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                            .build(),
                        true,
                    )
                }
        // 复用的旧实例不会走新建分支，因此音量必须在公共返回路径上按当前设置刷新，
        // 否则用户在设置里调整音量后，池中播放器会一直用旧值
        player.volume = AudioSettings.appVolume(appContext)
        inUse.add(player)
        return player
    }

    /** 归还播放器：池未满则留作复用，否则释放。非借出实例直接忽略。 */
    @Synchronized
    fun release(player: ExoPlayer) {
        if (!inUse.remove(player)) return
        try {
            player.stop()
            player.clearMediaItems()
            player.seekTo(0)
        } catch (_: Exception) {
        }
        if (pool.size < POOL_SIZE) {
            pool.addLast(player)
        } else {
            try {
                player.release()
            } catch (_: Exception) {
            }
        }
    }

    /**
     * 内存压力回收，由 MainApplication 在 onTrimMemory 中调用。
     *
     * 池常驻 [POOL_SIZE] 个 ExoPlayer，每个都持有 MediaCodec 硬解实例且不随内存压力收缩，
     * 后台时容易被系统判定为内存大户而杀进程。
     *
     * 语义固定如下，不改变 acquire/release 的契约：
     * - 空闲实例（在池中）直接 release，下次 acquire 时重新创建；
     * - 使用中的实例只 stop、不 release —— 调用方仍持有引用，release 后再使用会抛异常。
     */
    @Synchronized
    fun trimMemory() {
        val idle = pool.size
        pool.forEach { runCatching { it.release() } }
        pool.clear()
        inUse.forEach { runCatching { it.stop() } }
        if (idle > 0) PjmLogger.d(TAG, "内存压力回收：释放空闲播放器 " + idle + " 个，停止在用播放器 " + inUse.size + " 个")
    }

    /** 应用级清理；通常无需调用，进程结束时会自动释放。 */
    @Synchronized
    fun shutdown() {
        pool.forEach { runCatching { it.release() } }
        pool.clear()
        inUse.forEach { runCatching { it.release() } }
        inUse.clear()
    }
}
