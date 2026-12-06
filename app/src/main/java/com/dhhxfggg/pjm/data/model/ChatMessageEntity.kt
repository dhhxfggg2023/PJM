package com.dhhxfggg.pjm.data.model

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 一条聊天消息。
 *
 * **内容明文存**：聊天记录是随手留的对话，不是资产 ——
 * 换成密钥库加密的代价是换机/清数据后历史直接解不开。
 * 隐私靠「不参与云备份 + 一键清除（二次确认）」兜底。
 * 但 **API Key 不同**，它是第三方账号凭据，进 AndroidKeyStore（见 AiCredentialStore）。
 *
 * @property id 自增主键
 * @property sessionId 所属会话
 * @property role 角色：user / assistant / tool
 * @property content 消息正文（明文）
 * @property createdAt 产生时间
 * @property source 来源标记：remote 表示来自远端模型
 * @property toolName 当 role 为 tool 时，记录这是哪个工具的输出
 * @property toolCallId 当 role 为 tool 时，模型那次调用的标识。
 *   回喂给模型时要用**原生**的 role=tool 消息带上它（缺了部分服务端会 400），
 *   它也是「工具结果与哪次调用配对」的凭据。
 * @property reasoning 模型的推理过程（如果有）。
 *   单独存：它是内部草稿，界面上折叠显示，且**不回喂给模型**。
 * @property promptTokens 这一轮（含多步工具调用）消耗的输入 token；0 = 服务端没给
 * @property completionTokens 这一轮消耗的输出 token；0 = 服务端没给
 * @property reasoningTokens 输出里的思考 token；0 = 服务端没给
 * @property cachedTokens 输入里命中缓存的部分（**是 [promptTokens] 的子集**）；0 = 没命中或不报
 * @property requestRounds 这一轮一共发了几次请求（多步工具调用会 > 1）。
 *   和 token 一起显示，用户才看得懂「为什么一句话这么贵」。
 */
@Entity(
    tableName = "chat_messages",
    foreignKeys = [
        ForeignKey(
            entity = ChatSessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("sessionId"), Index("createdAt")],
)
data class ChatMessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: String,
    val role: String,
    val content: String,
    val createdAt: Long,
    val source: String = "remote",
    val toolName: String? = null,
    val toolCallId: String? = null,
    val reasoning: String? = null,
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val reasoningTokens: Int = 0,
    val requestRounds: Int = 0,
    val cachedTokens: Int = 0,
)
