package com.dhhxfggg.pjm.domain.util

import android.content.Context

/**
 * 文档阅读位置（PDF 页码）的持久化。
 *
 * ### 为什么要它
 * 播放器有续播，阅读器有段落记忆，只有 PDF 一直是「每次从第 1 页开始」：
 * 一份 200 页的手册，关掉再打开就得重新翻。这类「状态会重置」的地方正是
 * 用户感知得到的「不够成熟」，与字号/主题这些设置是否落库是同一类问题。
 *
 * ### 为什么和音视频位置分成两个存储
 * 两者量纲不同（毫秒 vs 页号），且 PDF 没有「总时长」可以拿来做有效性判断。
 * 混在一个键空间里会逼着读的一方去猜值域 —— 猜错的后果是跳到不存在的页。
 *
 * ### 键与有效性
 * 键用资源柜内的相对路径（理由见 [PlaybackPositionStore] 的类注释）。
 * 页码是 0 基；读取时按文档实际页数收窄，文档被换成更短的版本也不会越界。
 */
object DocumentPositionStore {
    private const val PREFS_NAME = "pjm_document_positions"

    /** 页码前缀：与以后的其它文档状态（缩放、书签）分开命名空间 */
    private const val KEY_PAGE_PREFIX = "page_"

    /**
     * 读取上次读到的页码（0 基）。
     *
     * @return 没有记录时返回 0
     */
    fun pageOf(
        context: Context,
        relativePath: String,
    ): Int =
        context
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_PAGE_PREFIX + relativePath, 0)
            .coerceAtLeast(0)

    /** 记录页码（0 基）。写失败不影响阅读，最多下次回到第 1 页。 */
    fun savePage(
        context: Context,
        relativePath: String,
        page: Int,
    ) {
        if (page < 0) return
        context
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_PAGE_PREFIX + relativePath, page)
            .apply()
    }
}
