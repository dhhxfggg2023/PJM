package com.dhhxfggg.pjm.domain.util

import android.content.Context
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.dhhxfggg.pjm.domain.audio.PjmPlayerFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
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

    /** 主线程作用域：ExoPlayer.volume 只能在创建线程修改 */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    init {
        scope.launch { AudioSettings.appVolumeFlow.collect { volume -> synchronized(this@DiscoveryPlayerPool) { inUse.forEach { it.volume = volume } } } }
    }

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
                ?: PjmPlayerFactory.create(appContext, handleAudioBecomingNoisy = true).apply {
                    // 发现页要「播完自动连播下一项」：必须关掉单曲循环，否则永远不会回调 STATE_ENDED
                    repeatMode = Player.REPEAT_MODE_OFF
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
            // 必须先关掉 playWhenReady 再 stop：stop() 不会清 playWhenReady，
            // 复用的实例下一次 setMediaItem + prepare() 会立刻自动起播。
            // 而真正的播放门控（isActive && !isScrolling && isAppVisible）在另一个
            // LaunchedEffect 里、晚一拍才执行 —— 滑动途中/后台会出现短暂出声。
            player.playWhenReady = false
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
        // 在用实例只 stop、不 release（调用方还持有引用）。
        // 但 stop() 之后播放器进入 IDLE：playWhenReady 仍为 true 也不会自动重新缓冲，
        // 而 UI 的恢复逻辑只是 play()，不 prepare() —— 结果就是
        // 「切后台再回来画面永久黑屏」，且没有任何自我恢复路径。
        // 这里统一重置为 IDLE 前的干净状态，并记下需要重新 prepare，
        // 由调用方（PlaybackRecovery）在恢复可见时先 prepare 再 play。
        inUse.forEach { player ->
            runCatching {
                player.playWhenReady = false
                player.stop()
            }
        }
        if (idle > 0) PjmLogger.d(TAG, "内存压力回收：释放空闲播放器 " + idle + " 个，停止在用播放器 " + inUse.size + " 个")
    }

    /**
     * 播放器是否被停到了 IDLE、需要先 prepare() 才能恢复播放。
     *
     * 判定必须**按实例**，不能用一个池级布尔：trimMemory 会停掉所有在用实例，
     * 而各个渲染器（视频 / 音频 / 详情页）各自的恢复时机不同；
     * 一个共享标记会被「第一个恢复的渲染器」清掉，其余实例便只 play() 不 prepare()，
     * 仍然卡在 IDLE —— 正是要修的「切后台回来黑屏/无声」。
     *
     * 因此直接读该实例自身的 playbackState：被 trim 停掉的必然是 STATE_IDLE，
     * 而正常 setMediaItem + prepare() 之后状态至少是 BUFFERING。
     */
    fun needsReprepare(player: ExoPlayer): Boolean = player.playbackState == Player.STATE_IDLE

    /**
     * 只回收空闲实例，不动在用播放器。
     *
     * 供 [MainApplication] 的 onLowMemory 使用：该回调在前台也会触发，
     * 而 [trimMemory] 会 stop 正在播放的实例，等于「看视频看到一半被打断」。
     */
    @Synchronized
    fun releaseIdle() {
        val idle = pool.size
        pool.forEach { runCatching { it.release() } }
        pool.clear()
        if (idle > 0) PjmLogger.d(TAG, "内存压力：释放空闲播放器 " + idle + " 个（在用实例保持播放）")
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
