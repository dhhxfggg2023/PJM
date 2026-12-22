package com.dhhxfggg.pjm.domain.audio

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import com.dhhxfggg.pjm.domain.util.AudioSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 应用内所有 ExoPlayer 的唯一创建入口。
 *
 * ### 为什么要统一
 * 原先三个播放器创建点（后台音频服务、发现页复用池、聊天语音）各自 new ExoPlayer：
 * 音量有的读 [AudioSettings.appVolume] 有的不读；均衡器只能靠系统全局效果，无法统一。
 * 统一从这里创建后：
 * 1. 每个播放器的音频输出都经过 [PjmEqualizerProcessor]，应用内播放共享同一份均衡配置；
 * 2. 应用内音量在创建时统一应用；
 * 3. 媒体音频属性（USAGE_MEDIA）统一声明，行为一致。
 *
 * 均衡器挂在各自的 AudioSink 上而不是系统 session 0：频响精确、无需权限、不干扰其他应用，
 * 也不依赖厂商 DSP。
 */
object PjmPlayerFactory {
    /**
     * 所有由工厂创建的播放器共享一个主线程音量订阅。
     * 用弱引用避免已释放的播放器被 permanently 持有。
     */
    private val volumeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val volumeListeners = java.util.Collections.synchronizedList(mutableListOf<java.lang.ref.WeakReference<ExoPlayer>>())

    init {
        volumeScope.launch {
            AudioSettings.appVolumeFlow.collect { volume ->
                volumeListeners.iterator().let { iterator ->
                    while (iterator.hasNext()) {
                        val player = iterator.next().get()
                        if (player == null) iterator.remove() else player.volume = volume
                    }
                }
            }
        }
    }

    /**
     * 创建一个带应用内音效链的播放器。
     *
     * @param context 任意 Context；内部转 applicationContext，避免播放器长期持有 Activity
     * @param handleAudioBecomingNoisy 拔耳机/断蓝牙时是否自动暂停（后台播放与聊天语音按需开启）
     */
    @OptIn(UnstableApi::class)
    fun create(
        context: Context,
        handleAudioBecomingNoisy: Boolean = true,
    ): ExoPlayer {
        val appContext = context.applicationContext ?: context
        val renderersFactory =
            object : DefaultRenderersFactory(appContext) {
                override fun buildAudioSink(
                    context: Context,
                    enableFloatOutput: Boolean,
                    enableAudioTrackPlaybackParams: Boolean,
                ): AudioSink {
                    // 注意：Media3 1.11 的 DefaultAudioSink 在浮点输出模式下不会把自定义 audioProcessors
                    // 加入管线（只有 16-bit 输出分支才挂）；DefaultRenderersFactory 默认 enableFloatOutput=false，
                    // 这里也显式关闭，确保均衡链永远经过真实 PCM。若将来要开浮点输出，需要先改造挂载方式。
                    val sink =
                        DefaultAudioSink
                            .Builder(context)
                            .setEnableFloatOutput(false)
                            .setEnableAudioOutputPlaybackParameters(enableAudioTrackPlaybackParams)
                            .setAudioProcessors(arrayOf(PjmEqualizerProcessor()))
                            .build()
                    return sink
                }
            }
        return ExoPlayer
            .Builder(appContext, renderersFactory)
            .build()
            .apply {
                volume = AudioSettings.appVolume(appContext)
                volumeListeners.add(java.lang.ref.WeakReference(this))
                setHandleAudioBecomingNoisy(handleAudioBecomingNoisy)
                setAudioAttributes(
                    AudioAttributes
                        .Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                        .build(),
                    true,
                )
            }
    }
}
