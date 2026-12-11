package com.dhhxfggg.pjm.ui.viewmodel

import androidx.compose.runtime.Immutable
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.ai.ChatAttachment
import java.io.File

/**
 * 气泡里能直接用的附件：把「库里的一条记录」和「磁盘上的一个文件」都解析好。
 *
 * ### 为什么在状态层解析，而不是让气泡自己去查
 * 气泡是列表项，一屏可能有十几个。每个气泡各查一次数据库、各 stat 一次文件，
 * 滚动时就是几十次查询 —— 这就是 N+1。状态层在**回读一次消息**时统一解析：
 * 一次附件查询、一次库内文件批量查询、几条本地文件 stat，与列表长度无关。
 *
 * ### 为什么两个来源都保留成字段而不是合成一个 File
 * 库内文件与私有目录文件的**打开方式不同**：前者走进库内查看器
 * （能左右滑同分类、能播、能分享），后者只有一份字节。
 * 合成一个 File 会让「在库里左右滑」这个能力悄悄消失。
 *
 * @property cabinetFile 库内有这条记录（且没被删）
 * @property localFile 私有目录里有这份字节
 */
@Immutable
data class AttachmentUi(
    val model: ChatAttachment,
    val cabinetFile: FileEntity?,
    val localFile: File?,
) {
    val kind: ChatAttachment.Kind get() = model.kind

    val name: String get() = model.name

    val size: Long get() = model.size

    val durationMs: Long get() = model.durationMs

    /**
     * 文件是否已经不在了。
     *
     * 两种都会发生：库里删掉了这个文件、或清缓存清掉了私有目录。
     * 气泡必须**如实**显示「已失效」，而不是画一个点不开的空卡片 ——
     * 后者让用户以为界面坏了。
     */
    val missing: Boolean
        get() = if (model.isFromCabinet) cabinetFile == null else localFile == null
}
