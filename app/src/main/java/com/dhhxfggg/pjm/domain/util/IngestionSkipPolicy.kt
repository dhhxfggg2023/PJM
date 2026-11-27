package com.dhhxfggg.pjm.domain.util

import com.dhhxfggg.pjm.data.model.TakeoverStatus

/**
 * 「这次导入要不要跳过」的判定，纯逻辑便于单测。
 *
 * 背景：分享导入与接管服务共用一张 `takeover_jobs` 账本，账本里的行表示
 * 「这个路径已被接管通道处理过」。旧实现只要查到行就跳过，不看状态，
 * 于是 `DELETE_FAILED`（已入库、但原图还在相册）的文件也无法再导入，
 * 而界面把跳过数固定写成 0 —— 用户看到的是「成功 0 · 跳过 0」的静默失败。
 */
internal object IngestionSkipPolicy {
    /**
     * 账本里已有该路径时，本次分享导入是否应当跳过。
     *
     * - `IMPORTED`：已入库且原文件已删/已进回收站 → 跳过（源文件多半已不在，再导会误报失败）
     * - `PENDING`：接管服务正在处理 → 跳过（避免两条通道同时写同一文件）
     * - `IMPORT_FAILED`：接管入库失败，文件仍在 → 由接管通道重试，分享侧跳过不重复记失败
     * - `DELETE_FAILED`：**不跳过** —— 已入库但原文件还在，用户主动再导入说明他要这份文件；
     *   库内文件按 UUID 命名，重复导入不会覆盖既有条目
     */
    fun shouldSkip(status: String?): Boolean {
        if (status == null) return false
        return status != TakeoverStatus.DELETE_FAILED
    }
}
