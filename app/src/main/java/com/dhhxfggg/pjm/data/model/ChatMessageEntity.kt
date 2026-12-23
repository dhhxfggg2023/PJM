package com.dhhxfggg.pjm.data.model

import androidx.compose.runtime.Immutable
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
 * @property toolStatus 当 role 为 tool 时，这次调用的**结局**：
 *   "ok" 成功 / "denied" 被授权策略拒绝 / "error" 执行出错 / null = 未知（旧数据）。
 *   单独存一列而不是从 content 里解析：被拒绝与执行失败在正文里长得一样
 *   （都只是一段 JSON 文本），用户分不出「AI 想做什么但被拦住了」与「AI 做失败了」——
 *   而这正是授权机制有没有在起作用最直接的信号。
 * @property toolCallId 当 role 为 tool 时，模型那次调用的标识。
 *   回喂给模型时要用**原生**的 role=tool 消息带上它（缺了部分服务端会 400），
 *   它也是「工具结果与哪次调用配对」的凭据。
 * @property reasoning 模型的推理过程（如果有）。
 *   单独存：它是内部草稿，界面上折叠显示，且**不回喂给模型**。
 * @property promptTokens 这一轮（含多步工具调用）消耗的输入 token；0 = 服务端没给
 * @property completionTokens 这一轮消耗的输出 token；0 = 服务端没给
 * @property reasoningTokens 输出里的思考 token；0 = 服务端没给
 * @property cachedTokens 输入里命中缓存的部分（**是 [promptTokens] 的子集**）；0 = 没命中或不报
 * @property contextTokens 最后一次请求实际喂进去的输入 token —— 也就是**上下文占用量**；
 *   0 = 服务端没给。它与 [promptTokens] 是两个数：多步工具调用会把整段历史重发多遍，
 *   合计值描述「这一问花了多少」，而占用量只由最后一次请求决定，两者不能互相替代。
 * @property requestRounds 这一轮一共发了几次请求（多步工具调用会 > 1）。
 *   和 token 一起显示，用户才看得懂「为什么一句话这么贵」。
 * @property imagePath 这条用户消息附图的**文件名**（存在 [com.dhhxfggg.pjm.domain.ai.ChatImageStore]
 *   管理的目录里），null = 没有图。存文件名而不是图片本身：
 *   聊天记录是**整段一次读出**的，图片塞进同一行会让每次回读都把全部图片
 *   重新搬进内存；存成文件则只有真正要显示的那几张会被读到。
 *   存文件名而不是绝对路径：应用数据目录可能整体搬家，绝对路径会失效。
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
@Immutable
data class ChatMessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: String,
    val role: String,
    val content: String,
    val createdAt: Long,
    val source: String = "remote",
    val toolName: String? = null,
    val toolStatus: String? = null,
    val toolCallId: String? = null,
    val reasoning: String? = null,
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val reasoningTokens: Int = 0,
    val requestRounds: Int = 0,
    val cachedTokens: Int = 0,
    val contextTokens: Int = 0,
    val imagePath: String? = null,
)
