package com.dhhxfggg.pjm.domain.ai

import androidx.compose.runtime.Immutable
import com.dhhxfggg.pjm.data.model.ChatAttachmentEntity
import com.dhhxfggg.pjm.domain.util.FileUtils

/**
 * 界面与服务层看到的附件。
 *
 * ### 为什么与数据库实体分开
 * 实体带着 `kind` 与 `source` 两个**字符串**列 —— 那是落库格式，改一次协议就动一次数据。
 * 这里把它们翻译成枚举与两个互斥的来源字段，调用方不必自己判断
 * 「这个字符串是什么意思、两个来源哪个非空」。
 *
 * @property relativePath 非 null = 资源柜里已有的文件（不复制字节）
 * @property localName 非 null = 聊天自己存的一份字节（见 [ChatAttachmentStore]）
 */
@Immutable
data class ChatAttachment(
    val id: Long,
    val messageId: Long,
    val kind: Kind,
    val name: String,
    val size: Long,
    val durationMs: Long,
    val mime: String?,
    val relativePath: String?,
    val localName: String?,
) {
    /** 打开方式（决定点一下之后进哪个查看器） */
    enum class Kind {
        Image,
        Video,
        Audio,
        File,
        ;

        companion object {
            /** 落库字符串 → 枚举；认不出来的一律当普通文件 */
            fun of(raw: String): Kind =
                when (raw) {
                    ChatAttachmentEntity.KIND_IMAGE -> Image
                    ChatAttachmentEntity.KIND_VIDEO -> Video
                    ChatAttachmentEntity.KIND_AUDIO -> Audio
                    else -> File
                }

            fun columnOf(kind: Kind): String =
                when (kind) {
                    Image -> ChatAttachmentEntity.KIND_IMAGE
                    Video -> ChatAttachmentEntity.KIND_VIDEO
                    Audio -> ChatAttachmentEntity.KIND_AUDIO
                    File -> ChatAttachmentEntity.KIND_FILE
                }

            /**
             * 按文件名与 MIME 判断打开方式。
             *
             * MIME 优先：系统相册/选择器给的 MIME 比扩展名可信
             * （`IMG_0001` 这种没有扩展名的文件也常见）。
             * 两者都没有时才当普通文件 —— 猜成图片会让查看器打开一张解不出来的图。
             */
            fun of(
                name: String,
                mime: String?,
            ): Kind {
                val m = mime?.lowercase()
                return when {
                    m != null && m.startsWith("image/") -> Image
                    m != null && m.startsWith("video/") -> Video
                    m != null && m.startsWith("audio/") -> Audio
                    FileUtils.isVideoFile(name) -> Video
                    FileUtils.isAudioFile(name) -> Audio
                    FileUtils.isImageFile(name) -> Image
                    else -> File
                }
            }
        }
    }

    /** 是否是资源柜里的文件 */
    val isFromCabinet: Boolean get() = relativePath != null
}

/** 数据库行 → 界面模型 */
fun ChatAttachmentEntity.toModel(): ChatAttachment =
    ChatAttachment(
        id = id,
        messageId = messageId,
        kind = ChatAttachment.Kind.of(kind),
        name = name,
        size = size,
        durationMs = durationMs,
        mime = mime,
        relativePath = relativePath,
        localName = localName,
    )

/**
 * 用户准备发出去的一个附件（还没落库）。
 *
 * ### 两个来源对应两条完全不同的处理路径
 * - [Cabinet]：文件已经在库里，**一个字节都不复制**。只记路径与展示信息，
 *   模型要看内容就自己调工具（`read_cabinet_file` / `view_cabinet_image`）。
 * - [Bytes]：字节在内存里（相册临时 URI、系统选择器读出来的流）。
 *   必须落一份到应用私有目录 —— 临时 URI 出了这个进程就失效了。
 */
sealed interface OutgoingAttachment {
    val displayName: String

    data class Cabinet(
        val relativePath: String,
        override val displayName: String,
        val size: Long,
        val mime: String? = null,
    ) : OutgoingAttachment

    data class Bytes(
        override val displayName: String,
        val bytes: ByteArray,
        val mime: String? = null,
    ) : OutgoingAttachment {
        // 字节数组走 equals 时比的是引用，会造出「同一条消息的两个附件不相等」的假象。
        override fun equals(other: Any?): Boolean =
            this === other ||
                (
                    other is Bytes &&
                        displayName == other.displayName &&
                        mime == other.mime &&
                        bytes.contentEquals(other.bytes)
                )

        override fun hashCode(): Int = 31 * (31 * displayName.hashCode() + (mime?.hashCode() ?: 0)) + bytes.contentHashCode()
    }
}
