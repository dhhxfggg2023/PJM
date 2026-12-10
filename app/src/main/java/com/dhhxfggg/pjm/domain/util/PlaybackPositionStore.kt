package com.dhhxfggg.pjm.domain.util

import android.content.Context

/**
 * 音视频播放位置的持久化存储。
 *
 * ### 为什么要它
 *
 * 成熟的播放器都会记住「上次播到哪儿」，用户下次打开同一个文件时从那里继续。
 * 没有这个能力时，视频每次都从 0 开始 —— 对一部两小时的电影，
 * 关掉再打开等于要重新拖进度条，是最刺眼的「不成熟」信号。
 *
 * ### 为什么存 SharedPreferences 而不是 Room
 *
 * 播放位置是**设备本地的播放状态**，不是用户数据：
 * - 它跟着文件走（文件被删，位置自然作废）；
 * - 它不需要备份、不需要跨设备同步、不需要被 AI 查询；
 * - 写入频繁（每次退出页面写一次），而 SharedPreferences 的单次写入是原子的。
 *
 * 放 Room 会让这张表承担它不需要的迁移与备份负担。
 *
 * ### 键的选择
 *
 * 用 `relativePath`（资源柜里的相对路径）而不是文件绝对路径：
 * 资源柜目录在应用私有目录下，绝对路径在**恢复出厂 / 换设备**后会变，
 * 相对路径不变。绝对路径做键会让「换设备后继续看」永远失效。
 *
 * 也不含 size / lastModified：同一个文件被替换了内容，续播位置从旧内容的位置继续，
 * 对用户没有意义（那个位置在新文件里可能根本不存在），但会浪费一次 seek。
 *
 * ### 位置的有效性
 *
 * [save] 记录位置时连同**总时长**一起存。[positionOf] 只有在位置明显小于总时长时才返回它 ——
 * 否则「看完了」的文件下次打开会直接跳到结尾，用户看到的是一片黑。
 */
object PlaybackPositionStore {
    private const val PREFS_NAME = "pjm_playback_positions"

    /** 位置前缀：区分「秒数」与其它可能的值域，便于以后扩展 */
    private const val KEY_POSITION_PREFIX = "pos_"

    /** 总时长前缀 */
    private const val KEY_DURATION_PREFIX = "dur_"

    /**
     * 判定「已看完」的阈值：位置落在总时长的最后 3% 内，视为看完。
     *
     * 取 3% 而不是「等于总长」是因为播放器的时间精度与舍入，
     * 播完时的 currentPosition 常常比 duration 少几十毫秒。
     */
    private const val COMPLETED_TAIL_RATIO = 0.97

    /** 少于这个秒数的位置没有续播价值（刚开始播） */
    private const val MIN_RESUMABLE_MS = 3_000L

    /**
     * 记录播放位置。
     *
     * @param relativePath 资源柜内的相对路径
     * @param positionMs 当前位置（毫秒）
     * @param durationMs 总时长（毫秒）；未知时传 0
     */
    fun save(
        context: Context,
        relativePath: String,
        positionMs: Long,
        durationMs: Long,
    ) {
        if (positionMs < MIN_RESUMABLE_MS) return
        runCatching {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val editor = prefs.edit()
            editor.putLong(KEY_POSITION_PREFIX + relativePath, positionMs)
            editor.putLong(KEY_DURATION_PREFIX + relativePath, durationMs)
            editor.apply()
        }
    }

    /**
     * 读回可续播的位置。
     *
     * @return 可续播的位置（毫秒）；没有记录、或已看完、或接近结尾时返回 null
     */
    fun positionOf(
        context: Context,
        relativePath: String,
    ): Long? {
        return runCatching {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val position = prefs.getLong(KEY_POSITION_PREFIX + relativePath, -1L)
            if (position < MIN_RESUMABLE_MS) return null
            val duration = prefs.getLong(KEY_DURATION_PREFIX + relativePath, 0L)
            if (duration > 0L && position >= (duration * COMPLETED_TAIL_RATIO).toLong()) {
                // 已经看到结尾了：下次从头播更有用
                return null
            }
            position
        }.getOrNull()
    }

    /** 清掉某个文件的播放位置（文件被删除、或用户选择重新开始） */
    fun clear(
        context: Context,
        relativePath: String,
    ) {
        runCatching {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val editor = prefs.edit()
            editor.remove(KEY_POSITION_PREFIX + relativePath)
            editor.remove(KEY_DURATION_PREFIX + relativePath)
            editor.apply()
        }
    }
}
