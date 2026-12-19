package com.dhhxfggg.pjm.domain.ai

import android.content.Context
import com.dhhxfggg.pjm.domain.util.PjmLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 聊天附件的本机字节存储（相册图、系统文件选择器挑来的文件）。
 *
 * ### 与 [ChatImageStore] 的分工
 * - [ChatImageStore] 只管**给模型看的那一张图**（`chat_images/`，统一 `.jpg`）。
 *   它服务的是「本轮输入」这条路：重新生成时要把同一张图再发一次。
 * - 本类管**附件实体**：视频、音频、PDF、压缩包，以及相册原图。
 *   它服务的是「点开就能看」这条路：扩展名必须保留，否则查看器认不出类型。
 *
 * 两者可能指向同一张相册图（一条消息既是「给模型的输入」也是「附件」），
 * 那时会各存一份 —— 代价是几十 KB，换来的是两条路各自的语义不互相污染。
 *
 * ### 为什么存文件名而不是绝对路径
 * 应用数据目录可能整体搬家（换机恢复、目录调整），绝对路径当场失效。
 */
@Singleton
class ChatAttachmentStore
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) {
        private val root: File get() = File(context.filesDir, DIR_NAME)

        /**
         * 落一份字节，返回文件名。
         *
         * 文件名用随机 UUID + 原扩展名：同名文件发两次是两件独立的事，
         * 按名字去重会让「删掉其中一条」带走另一条的附件。
         */
        fun save(
            bytes: ByteArray,
            extension: String?,
        ): String? =
            runCatching {
                val dir = root.apply { mkdirs() }
                val name = UUID.randomUUID().toString() + normalizeExtension(extension)
                File(dir, name).writeBytes(bytes)
                name
            }.onFailure { PjmLogger.w(TAG, "保存聊天附件失败", it) }
                .getOrNull()

        /** 附件的磁盘文件；不存在时返回 null（被清理过、或换了设备） */
        fun file(name: String): File? = runCatching { File(root, name).takeIf { it.isFile } }.getOrNull()

        /** 读回一份附件的字节；不存在或超过上限时返回 null（不把整份超大文件塞进堆） */
        fun readBytes(name: String): ByteArray? = file(name)?.let { runCatching { it.readBytesCapped() }.getOrNull() }

        /** 删除一份附件；文件不在也算成功 */
        fun delete(name: String) {
            runCatching { File(root, name).delete() }
        }

        /** 清空全部附件（一键清除聊天记录时用） */
        fun clearAll() {
            runCatching { root.deleteRecursively() }
        }

        companion object {
            private const val TAG = "ChatAttachmentStore"

            /** 附件目录名，位于应用私有 files 目录下 */
            private const val DIR_NAME = "chat_attachments"

            /**
             * 扩展名归一化。
             *
             * 只接受 `[a-z0-9]{1,8}`：扩展名最终会拼进文件名，
             * 系统给的字符串里带 `/`、`..` 或空格时，拼出来的路径会跑到目录外面，
             * 或者在磁盘上生成一个查看器认不出的怪文件名。
             */
            internal fun normalizeExtension(raw: String?): String {
                val cleaned =
                    raw
                        .orEmpty()
                        .trim()
                        .trimStart('.')
                        .lowercase()
                if (cleaned.isEmpty() || cleaned.length > 8) return ""
                if (!cleaned.all { it in 'a'..'z' || it in '0'..'9' }) return ""
                return ".$cleaned"
            }
        }
    }
