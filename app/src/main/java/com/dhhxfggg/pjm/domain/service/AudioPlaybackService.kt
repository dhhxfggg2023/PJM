package com.dhhxfggg.pjm.domain.service

import android.app.PendingIntent
import android.content.Intent
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.util.AudioSettings
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.domain.util.SleepTimerController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 后台音频播放服务（Media3 官方 MediaSessionService）。
 *
 * 睡眠助眠场景的关键：锁屏/退到后台后音频必须继续响，并且要有系统媒体通知
 * （锁屏能暂停/继续/调音量）。用官方的 MediaSessionService + MediaSession 实现，
 * 自己在页面里只拿 MediaController 控制，不再让播放器绑在 Composable 生命周期上。
 *
 * **睡眠定时器也在这里**（#197）：它是「播放多久后停」，属于播放生命周期的属性。
 * 放在页面里时，用户设完 30 分钟再返回列表，页面协程被取消、定时随之消失，
 * 而后台照放不误 —— 等于没设。服务是唯一一直活着的一方，定时器必须由它执行。
 *
 * Media3 的 @UnstableApi 是 androidx 的 opt-in 标记，不是 Kotlin 的 @RequiresOptIn：
 * 必须用 @androidx.annotation.OptIn，写成 Kotlin 的 @OptIn 只会得到编译警告，
 * 而 lint 的 UnsafeOptInUsageError 会直接让构建失败。
 */
@androidx.annotation.OptIn(UnstableApi::class)
class AudioPlaybackService : MediaSessionService() {
    private var mediaSession: MediaSession? = null
    private lateinit var player: ExoPlayer

    /** 播放中同步「应用内音量」的协程（ExoPlayer 只能在主线程访问） */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var volumeSyncJob: Job? = null

    /** 分钟制定时的等待任务：换设置时取消重来 */
    private var sleepTimerJob: Job? = null

    /** 按首数制已计到的首数 */
    private var playedSongCount = 0

    /** 上次计首的时间戳：同一次「播完一首」会同时来切歌与回绕两个信号 */
    private var lastSongCountAt = 0L

    /**
     * 上一次见过的曲目下标：只有下标真的变了才算「切歌」，防止与回绕重复计数。
     *
     * 必须是类字段而不是 listener 的属性初值：listener 本身是字段，初始化时早于 onCreate，
     * 那时 [player] 还没赋值，读它会抛 UninitializedPropertyAccessException（服务一建就崩）。
     */
    private var lastMediaIndex = 0

    override fun onCreate() {
        super.onCreate()
        // 系统均衡器挂在全局输出上（session 0），这里初始化一次；失败会自己记日志
        AudioSettings.applyEqualizer(this)
        player =
            ExoPlayer.Builder(this).build().apply {
                repeatMode = Player.REPEAT_MODE_ONE
                setWakeMode(androidx.media3.common.C.WAKE_MODE_NETWORK)
                // 拔耳机/断蓝牙自动暂停，避免突然外放
                setHandleAudioBecomingNoisy(true)
            }
        player.volume = AudioSettings.appVolume(this)
        lastMediaIndex = player.currentMediaItemIndex
        startVolumeSync()
        // 定时关闭由服务执行：页面只是设置与显示
        player.addListener(sleepSongListener)
        // 分钟制：只在「分钟数或到期时刻」变化时重排等待任务。
        // 不能直接 collect 整个 State：等待任务每秒会刷新一次剩余时间（leftMs），
        // 那会让这里每秒重启一次任务，把正在计时的协程自己取消掉。
        scope.launch {
            SleepTimerController.state
                .map { it.minutes to it.deadlineAtMs }
                .distinctUntilChanged()
                .collect { (minutes, deadlineAtMs) ->
                    sleepTimerJob?.cancel()
                    sleepTimerJob = null
                    if (minutes > 0) {
                        sleepTimerJob = scope.launch { awaitMinutesTimer(deadlineAtMs) }
                    }
                }
        }
        // 按首数制：换歌数时从头计数
        scope.launch {
            var lastSongs = -1
            SleepTimerController.state.collect { state ->
                if (state.songs != lastSongs) {
                    lastSongs = state.songs
                    playedSongCount = 0
                    lastSongCountAt = 0L
                }
            }
        }
        // 点通知/锁屏回到 App
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        val sessionBuilder = MediaSession.Builder(this, player)
        if (launchIntent != null) {
            sessionBuilder.setSessionActivity(
                PendingIntent.getActivity(
                    this,
                    0,
                    launchIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
        }
        mediaSession = sessionBuilder.build()

        // 播放通知的渠道：显式建一个 IMPORTANCE_LOW 的渠道并交给 Media3。
        //
        // ### 为什么要自己管渠道
        // Media3 默认会建一个叫 `default_channel_id` 的渠道，重要性由它自己决定。
        // 那带来两个问题：
        //  1. 渠道名是英文默认值，用户在系统「通知」页看到一串看不懂的东西；
        //  2. 重要性偏「有明显感知」的一档 —— 助眠播放时偶有提示音/横幅，
        //     而这是用户**主动**在听的，不需要系统再提醒他一次。
        //
        // 自己建渠道后：名字是「正在播放」、重要性 LOW（无声音、无横幅）。
        // 媒体通知本身**必须保留** —— 那是锁屏/通知栏控制播放的唯一入口。
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            val nm = getSystemService(android.app.NotificationManager::class.java)
            if (nm != null && nm.getNotificationChannel(AUDIO_CHANNEL_ID) == null) {
                val channel = android.app.NotificationChannel(AUDIO_CHANNEL_ID, getString(R.string.audio_channel_playback), android.app.NotificationManager.IMPORTANCE_LOW)
                channel.description = getString(R.string.audio_channel_playback_desc)
                channel.setShowBadge(false)
                channel.setSound(null, null)
                channel.enableVibration(false)
                // 锁屏可见：用户要看得到播放控制（与接管通知相反，那个要隐藏）
                channel.lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
                nm.createNotificationChannel(channel)
            }
        }
        // 把渠道交给 Media3 的通知提供者。这是 Service 的方法，不是 Builder 的。
        setMediaNotificationProvider(
            androidx.media3.session.DefaultMediaNotificationProvider
                .Builder(this)
                .setChannelId(AUDIO_CHANNEL_ID)
                .build(),
        )
    }

    /**
     * 播放中同步「应用内音量」。
     *
     * `player.volume` 原先只在 onCreate 读一次 —— 用户在设置页播放中调音量
     * 要等 MediaSessionService 被重新创建才生效。AudioSettings 只提供同步读取接口
     * （本轮改造范围不含 domain/util），因此只在【播放中】按 500ms 轮询：
     * 读的是进程内 SharedPreferences 内存值，暂停/停止时完全空转，代价可忽略。
     */
    private fun startVolumeSync() {
        if (volumeSyncJob != null) return
        volumeSyncJob =
            scope.launch {
                var applied = player.volume
                while (isActive) {
                    delay(VOLUME_SYNC_INTERVAL_MS)
                    if (!player.isPlaying) continue
                    val target = AudioSettings.appVolume(this@AudioPlaybackService)
                    if (target != applied) {
                        player.volume = target
                        applied = target
                    }
                }
            }
    }

    /**
     * 分钟制定时：到点暂停播放。
     *
     * 按**墙钟绝对时刻**算，而不是「从现在开始数 N 分钟」：
     * 服务可能晚些才起来或被系统重建，只认绝对时刻才不会把计时重新拉长一遍。
     */
    private suspend fun awaitMinutesTimer(deadlineAtMs: Long) {
        while (currentCoroutineContext().isActive) {
            val left = deadlineAtMs - System.currentTimeMillis()
            if (left <= 0L) break
            SleepTimerController.updateLeftMs(left)
            // 每秒刷新一次剩余时间显示；最后一秒精确等完
            delay(minOf(left, 1000L))
        }
        pauseNow()
        SleepTimerController.clear()
    }

    /**
     * 按首数定时：每「自然播完一首」计数加一。
     *
     * 只认 onMediaItemTransition(AUTO) 不够 —— 单曲循环没有 item transition，只会原地回绕，
     * 「播完 N 首暂停」永远不会触发。因此两个信号都算一次：
     * 1. 列表里自动切到下一首：MEDIA_ITEM_TRANSITION_REASON_AUTO；
     * 2. 单曲循环原地回绕：onPositionDiscontinuity(AUTO_TRANSITION) 且曲目没变，并做位置回绕校验，
     *    seek / 拖动进度条 / 手动切歌（REASON_SEEK、REASON_SKIP）都不计数。
     */
    private val sleepSongListener =
        object : Player.Listener {
            override fun onMediaItemTransition(
                mediaItem: MediaItem?,
                reason: Int,
            ) {
                val index = player.currentMediaItemIndex
                val autoAdvance = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO && index != lastMediaIndex
                val singleRepeat = reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT && index == lastMediaIndex
                if (autoAdvance || singleRepeat) countPlayedSong()
                lastMediaIndex = index
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                // 顺序播放放到最后一首自然结束：没有下一首可切，但这一首确实播完了，
                // 「播完 N 首暂停」要把它算进去（循环模式不会进入 ENDED，不会重复计数）
                if (playbackState == Player.STATE_ENDED) countPlayedSong()
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                val repeatWrap =
                    reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION &&
                        oldPosition.mediaItemIndex == newPosition.mediaItemIndex &&
                        newPosition.positionMs <= REPEAT_WRAP_TOLERANCE_MS &&
                        oldPosition.positionMs >= newPosition.positionMs
                if (repeatWrap) countPlayedSong()
            }
        }

    /** 计数一次「播完一首」；到点就停播并清掉定时 */
    private fun countPlayedSong() {
        val target = SleepTimerController.state.value.songs
        if (target <= 0) return
        val now = SystemClock.elapsedRealtime()
        // 同一次「播完一首」可能同时来 onMediaItemTransition 和 onPositionDiscontinuity
        if (now - lastSongCountAt < SONG_COUNT_DEBOUNCE_MS) return
        lastSongCountAt = now
        playedSongCount += 1
        if (playedSongCount < target) return
        playedSongCount = 0
        // 暂停放在「下一首已经就绪」之后：回绕/切歌的瞬间 setMediaItems 会先清空曲目，
        // 直接 pause 会被随后的 prepare+play 覆盖
        pauseNow()
        SleepTimerController.clear()
    }

    /** 延后一帧再暂停，让随后的 prepare+play 先落地 */
    private fun pauseNow() {
        scope.launch {
            delay(AFTER_PLAY_DELAY_MS)
            player.pause()
        }
    }

    /**
     * 只把会话交给可信的控制方（#1）。
     *
     * 本服务是 exported 的（Media3 要求这样才能被 SystemUI / 蓝牙 / 车机发现），
     * 设备上任意应用都能 bind 它、读到 `PlaybackState.metadata`（资源柜里的真实显示名与封面），
     * 还能下发播放控制。
     *
     * 这里按「只服务可信控制方」取舍：自己的包名 + Media3 判定为系统可信的控制方
     * （SystemUI / 蓝牙 / 车机 —— Media3 已校验它们的包名与签名）。
     * 不可信的控制方拿不到 session，读不到 metadata、也发不出播放命令。
     */
    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        val trusted =
            MediaSessionTrust.isTrustedController(
                packageName = controllerInfo.packageName,
                systemTrusted = controllerInfo.isTrusted,
                ownPackage = packageName,
            )
        if (!trusted) {
            PjmLogger.w("AudioPlaybackService", "拒绝不可信的媒体控制方: " + controllerInfo.packageName)
            return null
        }
        return mediaSession
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // 用户把任务划掉时，如果没在播就收掉服务；正在播（助眠/后台听）则继续
        if (mediaSession?.player?.isPlaying != true) {
            stopSelf()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        volumeSyncJob?.cancel()
        volumeSyncJob = null
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        scope.cancel()
        mediaSession?.run {
            player.release()
            release()
        }
        mediaSession = null
        super.onDestroy()
    }

    companion object {
        /** 播放通知的渠道 id：与 Media3 默认的 `default_channel_id` 区分，由本应用自己管理 */
        private const val AUDIO_CHANNEL_ID = "audio_playback_channel"

        /** 播放中检查「应用内音量」的间隔：够快让音量条听起来即时，又不至于空转 */
        private const val VOLUME_SYNC_INTERVAL_MS = 500L

        /** 单曲循环回绕判定：新位置在这以内、旧位置不小于它，才算「播完一遍」而不是 seek */
        private const val REPEAT_WRAP_TOLERANCE_MS = 1500L

        /** 「播完一首」的去重窗口：同一次回绕/切歌最多只算一首 */
        private const val SONG_COUNT_DEBOUNCE_MS = 2000L

        /** 按首数定时到点后，等下一首起播再暂停的延迟 */
        private const val AFTER_PLAY_DELAY_MS = 250L
    }
}
