package com.dhhxfggg.pjm.domain.ai.tool

import android.content.Context
import com.dhhxfggg.pjm.data.db.FileDao
import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 让 AI 把文件**发给用户**（显示在这条回答下面，用户点开就能看/播）。
 *
 * ### 两种来源，一条通路
 * - **库内**：给 `path`，只记引用，一个字节都不复制 —— 与用户从资源柜发附件一致。
 * - **库外**：给 `filename` + `content`，由 [com.dhhxfggg.pjm.domain.ai.ChatService]
 *   落一份到聊天私有目录。这是「你帮我把这些整理成 md 发我」那条路：
 *   模型产出的内容本身就是文件，它不在库里，也不该塞进库里。
 *
 * 未来的「从网上找文件发给我」会走同一条库外通路：下载得到字节 → 落私有目录 →
 * 一个附件行。这里刻意不区分「本地生成」与「网络下载」——
 * 对用户而言都是「AI 发给我一个文件」。
 *
 * ### 为什么它不改任何东西
 * 它只**读**库内元数据（[AiActionClass.READ_META]）并声明「我要把这条发出去」，
 * 真正的附件行由 ChatService 在落库回答时写入 —— 工具碰不到聊天记录。
 * 这样「模型提议 → 领域层执行」的边界不变：工具不能自己往对话里塞消息。
 *
 * ### 输出里的 `sent` / `sent_content` 是隐性契约
 * ChatService 靠它们把附件挂到回答上（见 `ChatService.collectSentFiles`）。
 * **payload 必须是 JSON 对象**（不是「字符串包着 JSON」）：那边要按字段取值，
 * 传字符串会被判成「没有附件」—— 而且失效得非常安静（见 `sentPayloadObject` 的注释）。
 * 改字段名必须同步改那边，否则模型以为发了、用户什么都没收到。
 */
@Singleton
class SendToUserTool
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val fileDao: FileDao,
    ) : AiTool {
        override val name: String = "send_file_to_user"

        override val description: String =
            "把一个文件发给用户，它会以附件卡片出现在你的回答下方，用户点开就能查看/播放。" +
                "两种用法：" +
                "① 库里已有的文件：传 path（来自 list_cabinet 的 path 字段）；" +
                "② 你生成的文件：传 filename 与 content（纯文本内容），它会落成一份真实文件发给用户，" +
                "适合「把结果整理成 md/txt 发我」。文件名要带扩展名，例如 notes.md。" +
                "总大小不超过 ${MAX_CONTENT_BYTES / 1024} KB。"

        override val actionClass: AiActionClass = AiActionClass.READ_META

        override val parameters: String =
            ToolParameters.objectSchema(
                mapOf(
                    "path" to prop(ToolParameters.Type.STRING, "库内相对路径（库内文件用；与 filename/content 二选一）"),
                    "filename" to prop(ToolParameters.Type.STRING, "生成的文件名，要带扩展名，例如 notes.md"),
                    "content" to prop(ToolParameters.Type.STRING, "生成的文件内容（纯文本）"),
                    "note" to prop(ToolParameters.Type.STRING, "可选的说明"),
                ),
                required = emptyList(),
            )

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope {
            val note =
                args["note"]
                    ?.let { (it as? JsonPrimitive)?.content }
                    ?.takeIf { it.isNotBlank() }
            val path =
                args["path"]
                    ?.let { (it as? JsonPrimitive)?.content }
                    ?.takeIf { it.isNotBlank() }
            if (path != null) return sendCabinetFile(path, note)

            val filename =
                args["filename"]
                    ?.let { (it as? JsonPrimitive)?.content }
                    ?.trim()
                    ?.takeIf { it.isNotBlank() }
            val content =
                args["content"]
                    ?.let { (it as? JsonPrimitive)?.content }
                    ?: return ToolEnvelope.Error(toolName = name, message = "缺少 path，或缺少 filename + content")
            if (filename == null) {
                return ToolEnvelope.Error(toolName = name, message = "生成文件时必须给 filename（要带扩展名）")
            }
            // 扩展名不能由模型随便写到路径外：只留字母数字，长度有限
            val safeName = sanitizeFileName(filename)
            val bytes = content.toByteArray(Charsets.UTF_8)
            if (bytes.size > MAX_CONTENT_BYTES) {
                return ToolEnvelope.Error(
                    toolName = name,
                    message = "内容太大（${bytes.size / 1024} KB），单次上限 ${MAX_CONTENT_BYTES / 1024} KB",
                )
            }
            // payload 必须是 JSON 对象：ChatService 按字段取 sent_content / sent_name
            // （字符串包着 JSON 会被判成「没有附件」，见 sentPayloadObject）
            return ToolEnvelope.Ok(
                toolName = name,
                payload =
                    buildJsonObject {
                        put("sent_name", JsonPrimitive(safeName))
                        put("sent_content", JsonPrimitive(content))
                        put("size", JsonPrimitive(bytes.size))
                        note?.let { put("note", JsonPrimitive(it)) }
                        put("hint", JsonPrimitive("已生成文件并放进回答下方的附件卡片。"))
                    },
            )
        }

        /** 库里已有的文件：只声明引用，附件行由 ChatService 写 */
        private suspend fun sendCabinetFile(
            path: String,
            note: String?,
        ): ToolEnvelope {
            val entity =
                withContext(Dispatchers.IO) { runCatching { fileDao.findByRelativePath(path) }.getOrNull() }
                    ?: return ToolEnvelope.Error(toolName = name, message = "资源柜里没有这个文件：$path")
            val payload =
                buildJsonObject {
                    put("sent", JsonPrimitive(entity.relativePath))
                    put("name", JsonPrimitive(entity.name))
                    put("size", JsonPrimitive(entity.size))
                    put("category", JsonPrimitive(entity.category))
                    note?.let { put("note", JsonPrimitive(it)) }
                    put("hint", JsonPrimitive("已放进回答下方的附件卡片，用户可以看到并打开。"))
                }
            return ToolEnvelope.Ok(toolName = name, payload = payload)
        }

        /**
         * 文件名归一化：去掉路径分隔符与控制字符，限制长度，保留扩展名。
         *
         * 模型给的名字是不可信输入，而它会被拼进应用私有目录下的真实文件名 ——
         * 出现 `../` 就能写到目录外面去。
         */
        private fun sanitizeFileName(raw: String): String {
            val cleaned =
                raw
                    .replace('/', '_')
                    .replace('\\', '_')
                    .filterNot { it.isISOControl() }
                    .trim()
                    .trimStart('.')
                    .take(80)
            return cleaned.ifBlank { "ai-file.txt" }
        }

        private companion object {
            /** 生成内容的上限：再大就不该走「塞进一次工具调用」这条路 */
            const val MAX_CONTENT_BYTES = 512 * 1024
        }
    }
