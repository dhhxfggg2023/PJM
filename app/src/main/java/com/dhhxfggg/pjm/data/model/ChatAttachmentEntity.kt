package com.dhhxfggg.pjm.data.model

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 一条消息带的一个附件。
 *
 * ### 为什么单独一张表，而不是在消息行上加几个列
 * 一条消息可以带多个附件（QQ 那种「一张图 + 一个压缩包」），
 * 而消息行是**整段一次读出**的：附件塞进同一行就要么限死数量、
 * 要么把 JSON 塞进一个 TEXT 列 —— 后者每次回读都要在内存里 parse 整段 JSON，
 * 而绝大多数消息根本没有附件。
 *
 * 独立成表后：
 *  - 一条消息 0..N 个附件，结构由外键保证；
 *  - 回读一个会话的附件是**一条** join 查询（见 `ChatDao.attachmentsOfSession`），
 *    不会变成「每条消息查一次」的 N+1；
 *  - 删消息/删会话时外键 CASCADE 连带删掉，不会留孤儿行。
 *
 * ### 两种来源，两套语义
 * - [SOURCE_CABINET]：附件是**资源柜里已有的文件**。只存 [relativePath]，
 *   不复制字节 —— 库里几万个文件，每发一次就复制一份等于把库翻倍。
 *   打开时按这个路径走库内查看器，**没有下载、没有转码、没有等待**。
 * - [SOURCE_LOCAL]：附件是聊天自己的一份字节（相册临时 URI、或用户从系统
 *   文件选择器挑来的文件）。字节落在 `chat_attachments/` 目录，这里只存 [localName]。
 *  相册 URI 只在本次进程内有效，不落一份就再也还原不出这张图。
 *
 * @property messageId 所属消息（外键，CASCADE）
 * @property kind 展示类型：image / video / audio / file。**按打开方式分**，
 *   不是按扩展名分 —— 决定点一下之后打开哪个查看器。
 * @property source cabinet / local，见上面的两套语义
 * @property relativePath 库内相对路径（cabinet 源）；local 源为 null
 * @property localName 应用私有目录下的文件名（local 源）；cabinet 源为 null
 * @property name 发送那一刻的**展示名快照**。文件后来被改名/删掉时，
 *   气泡里仍然显示得出当时发的是哪一个 —— 不留快照就只剩一个路径，
 *   而路径解析失败时界面上是一行空白。
 * @property size 字节数快照（0 = 未知）
 * @property mime MIME 快照（可空：库里很多文件没有可信的 MIME）
 * @property durationMs 视频/音频时长毫秒；0 = 未知（不显示时长角标）
 * @property createdAt 发送时间
 */
@Entity(
    tableName = "chat_attachments",
    foreignKeys = [
        ForeignKey(
            entity = ChatMessageEntity::class,
            parentColumns = ["id"],
            childColumns = ["messageId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("messageId")],
)
data class ChatAttachmentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val messageId: Long,
    val kind: String,
    val source: String,
    val relativePath: String? = null,
    val localName: String? = null,
    val name: String,
    val size: Long = 0,
    val mime: String? = null,
    val durationMs: Long = 0,
    val createdAt: Long = 0,
    /**
     * 文本类附件的正文快照（已截断，见 `ChatService.TEXT_INLINE_BYTES`）。
     *
     * ### 为什么要把正文存下来
     * 模型每次请求都要看历史里的附件说明：不存的话，每次装配请求都要
     * 重新读一遍磁盘、再猜一次编码 —— 一轮对话里有五条带 txt 的消息，
     * 就是每轮五次读盘加五次编码检测，而结果永远一样。
     * 存下来之后，「谁发的什么内容」在落库那一刻就定死了，
     * 也与「重新生成」看到的内容完全一致。
     *
     * 非文本附件为 null（图片、视频、音频、压缩包都没有可读正文）。
     */
    val text: String? = null,
) {
    companion object {
        const val KIND_IMAGE = "image"
        const val KIND_VIDEO = "video"
        const val KIND_AUDIO = "audio"
        const val KIND_FILE = "file"

        const val SOURCE_CABINET = "cabinet"
        const val SOURCE_LOCAL = "local"
    }
}
