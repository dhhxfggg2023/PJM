package com.dhhxfggg.pjm.domain.ai

import android.content.Context
import com.dhhxfggg.pjm.domain.util.PjmLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 聊天附图的本机存储。
 *
 * ### 为什么落在文件里，而不是塞进数据库行
 * 聊天记录是**整段一次读出**的（回读一次历史就是一次全表查询）。
 * 图片塞进同一行时，每读一条消息都要把几十上百 KB 的字节搬进内存 ——
 * 打开一个有几十张图的会话，只为画屏上那两三条也要先搬完全部。
 * 存成文件后，只有真正要显示的那几张才会被读到。
 *
 * ### 为什么存文件名而不是绝对路径
 * 应用的数据目录可能整体搬家（换设备恢复、目录结构调整），
 * 库里的绝对路径会当场失效。文件名在目录内部是稳定的，
 * 目录本身每次都由 [context] 重新算。
 *
 * ### 文件只增不减的边界
 * 消息删除时图片文件由 [delete] 一起删；会话整体删除走 [deleteSessionDir]。
 * 这两处都必须被调用 —— 否则记录没了、图片还在，应用目录会单调增长。
 */
@Singleton
class ChatImageStore
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) {
        private val root: File get() = File(context.filesDir, DIR_NAME)

        /**
         * 保存一张图，返回它的文件名。
         *
         * 文件名用随机 UUID：同一张图被发两次是两件独立的事，
         * 按内容去重会让「删掉其中一条」带走另一条的图。
         */
        fun save(bytes: ByteArray): String? =
            runCatching {
                val dir = root.apply { mkdirs() }
                val name = UUID.randomUUID().toString() + SUFFIX
                File(dir, name).writeBytes(bytes)
                name
            }.onFailure { PjmLogger.w(TAG, "保存聊天附图失败", it) }
                .getOrNull()

        /** 读回一张图；文件不在或超过上限时返回 null（被清理过、换了设备、或不是合法的聊天附图） */
        fun load(name: String): ByteArray? = runCatching { File(root, name).takeIf { it.isFile }?.readBytesCapped() }.getOrNull()

        /**
         * 这张图的磁盘文件；不在时返回 null。
         *
         * 给「v27 之前的历史附件」用：那些图在 27 版之前只记在
         * `chat_messages.imagePath` 上，字节在本目录里，而新附件在
         * `chat_attachments/`。查看器要能同时找到两边，所以需要这个访问口。
         */
        fun file(name: String): File? = runCatching { File(root, name).takeIf { it.isFile } }.getOrNull()

        /** 删除一张图；文件不在也算成功 */
        fun delete(name: String) {
            runCatching { File(root, name).delete() }
        }

        /** 清空全部附图（一键清除聊天记录时用） */
        fun clearAll() {
            runCatching { root.deleteRecursively() }
        }

        companion object {
            private const val TAG = "ChatImageStore"

            /** 图片目录名，位于应用私有 files 目录下 */
            private const val DIR_NAME = "chat_images"

            /** 统一扩展名：字节在写盘前已被重新编码成 JPEG */
            private const val SUFFIX = ".jpg"
        }
    }
