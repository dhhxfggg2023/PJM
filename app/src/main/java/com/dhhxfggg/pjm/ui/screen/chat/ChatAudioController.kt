package com.dhhxfggg.pjm.ui.screen.chat

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import com.dhhxfggg.pjm.domain.audio.PjmPlayerFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

/**
 * 聊天里那条音频的播放器。
 *
 * ### 为什么整个页面只有一个
 * 一个 ExoPlayer 实例要占硬解器与音频焦点。每个气泡各建一个的话，
 * 一屏五条音频就是五个实例 —— 而且它们会**同时出声**。
 * 这里只有一个：换条播放时先把上一条停掉并释放。
 *
 * ### 为什么状态放在控制器里而不是气泡里
 * 气泡在 LazyColumn 里会被回收：滚动时「正在播的那条」滚出屏幕，
 * 状态若挂在气泡的 remember 上，滚回来就变成「没在播」，进度也归零。
 * 控制器活在整个聊天页的生命周期里，滚动不影响它。
 *
 * @property id 正在播/暂停的那条附件的 id；null = 没有
 * @property playing 是否正在出声（暂停时为 false，进度保留）
 * @property positionMs 当前播放位置
 * @property durationMs 时长：优先用播放器解出来的，解不出来才用发送时的快照
 */
@Stable
internal class ChatAudioController(
    private val appContext: Context,
    private val scope: CoroutineScope,
) {
    data class State(
        val id: Long? = null,
        val playing: Boolean = false,
        val positionMs: Long = 0L,
        val durationMs: Long = 0L,
    )

    var state by mutableStateOf(State())
        private set

    private var player: ExoPlayer? = null
    private var ticker: Job? = null

    /**
     * 播放/暂停这一条。
     *
     * 同一条：只切换播放状态，**不重建播放器**（重建会让进度归零，
     * 用户暂停一下再继续就回到开头了）。
     * 换一条：释放旧的再建新的 —— ExoPlayer 不支持换源保留进度。
     */
    fun toggle(
        id: Long,
        file: File,
        knownDurationMs: Long,
    ) {
        if (state.id == id) {
            val p = player
            if (p != null) {
                if (p.isPlaying) p.pause() else p.play()
                state = state.copy(playing = p.isPlaying)
                return
            }
        }
        release()
        val built =
            runCatching {
                // 与后台音频/发现页同一个入口：经过应用内均衡器并应用应用内音量
                PjmPlayerFactory.create(appContext, handleAudioBecomingNoisy = true).apply {
                    setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
                    prepare()
                    playWhenReady = true
                }
            }.getOrNull()
        if (built == null) {
            state = State()
            return
        }
        player = built
        state = State(id = id, playing = true, positionMs = 0L, durationMs = knownDurationMs)
        ticker?.cancel()
        ticker =
            scope.launch {
                while (isActive) {
                    delay(POLL_MS)
                    val p = player ?: break
                    val duration = p.duration.takeIf { it > 0 } ?: state.durationMs
                    state =
                        state.copy(
                            playing = p.isPlaying,
                            positionMs = p.currentPosition.coerceAtLeast(0L),
                            durationMs = duration,
                        )
                    // 播完了：停在结尾并切回「未播放」状态，下次点就从头开始
                    if (p.playbackState == ExoPlayer.STATE_ENDED) {
                        p.seekTo(0)
                        p.pause()
                        state = state.copy(playing = false, positionMs = 0L)
                    }
                }
            }
    }

    /** 拖动进度（气泡里的进度条点击） */
    fun seekTo(
        id: Long,
        fraction: Float,
    ) {
        val p = player ?: return
        if (state.id != id) return
        val duration = p.duration.takeIf { it > 0 } ?: state.durationMs
        if (duration <= 0L) return
        val target = (duration * fraction.coerceIn(0f, 1f)).toLong()
        p.seekTo(target)
        state = state.copy(positionMs = target)
    }

    /** 页面离开时释放：不释放会让退出聊天后还在出声 */
    fun release() {
        ticker?.cancel()
        ticker = null
        player?.let {
            runCatching {
                it.stop()
                it.release()
            }
        }
        player = null
        state = State()
    }

    private companion object {
        /** 进度轮询间隔：200ms 足够让进度条看起来连续，又不至于每帧都问播放器 */
        const val POLL_MS = 200L
    }
}
