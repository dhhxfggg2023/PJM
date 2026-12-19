package com.dhhxfggg.pjm.domain.ai

import com.dhhxfggg.pjm.data.db.ChatDao
import com.dhhxfggg.pjm.data.model.ChatAttachmentEntity
import com.dhhxfggg.pjm.domain.util.FileUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive

/**
 * 聊天附件协作者：负责附件落盘、正文快照、视觉输入（图片/PDF 渲染）、
 * 工具回执文件收集与请求中的附件说明。
 *
 * 从 ChatService 拆出；ChatService 只保留会话/轮次编排与对外的薄委托。
 */
internal class ChatAttachmentPreparer(
    private val chatDao: ChatDao,
    private val providerStore: AiProviderStore,
    private val fileUploader: AiFileUploader,
    private val attachmentStore: ChatAttachmentStore,
    private val imageStore: ChatImageStore,
    private val cabinetFiles: CabinetFileLocator,
) {
    companion object {
        internal const val TEXT_INLINE_BYTES = 64 * 1024
        private const val TRUNCATED_MARK = "\n\n…（这个文件太长，只发送了前面一部分）"
        internal const val MAX_VISION_IMAGES = 8
        internal const val MAX_PDF_PAGES = 5
        private const val TAG = "ChatAttachmentPreparer"
    }

    /**
     * 把这条消息里的 PDF 上传到服务端，换回 `file_id` 存进附件行。
     *
     * ### 为什么只传 PDF
     * 纯文本类文件已经内联进请求正文（便宜、即时），图片走视觉输入；
     * 只有 PDF 这类**二进制排版文档**才需要服务端解析。
     * 传一个服务端不支持的类型只会换来 400，还会让整轮请求失败。
     *
     * ### 为什么失败不报错
     * 上传失败（网关不支持 `/files`、解析超时、配额不足）只该降级：
     * 装配阶段发现没有 `file_id`，会自动把 PDF 前几页渲染成图片发出去。
     * 让整条消息发不出去，比「看不了 PDF」严重得多。
     */
    suspend fun uploadDocuments(messageId: Long) {
        val profile = providerStore.loadActive() ?: return
        if (!profile.nativeFiles) return
        val targets =
            chatDao
                .attachmentsOfMessage(messageId)
                .filter { it.remoteFileId.isNullOrBlank() && isPdf(it) }
        if (targets.isEmpty()) return
        targets.forEach { row ->
            val file = fileOf(row) ?: return@forEach
            val id =
                fileUploader.upload(
                    baseUrl = profile.baseUrl,
                    profileId = profile.id,
                    purpose = profile.filePurpose,
                    file = file,
                    mime = "application/pdf",
                ) ?: return@forEach
            chatDao.setRemoteFileId(row.id, id)
        }
    }

    /**
     * 从工具回执里认出「AI 要发给用户的文件」。
     *
     * ### 两种来源
     * - `sent`：库内路径，只记引用（与用户从资源柜发附件同一个语义）；
     * - `sent_content` + `sent_name`：AI 生成的内容，落一份到聊天私有目录。
     *   这条路将来也能承载「从网上找到的文件」—— 对用户来说都是「AI 发给我一个文件」。
     *
     * ### 为什么解析工具回执而不是让工具直接写库
     * 工具的执行结果是**给模型看的**，聊天记录是**给用户看的**，两者不能混：
     * 让工具自己往 chat_messages 里插行，等于把「模型提议 → 领域层执行」
     * 这条边界拆了，工具就获得了往对话里塞内容的能力。
     *
     * 字段名是工具与本函数之间的隐性契约：改名要同时改两边，
     * 否则失效方式非常安静 —— 模型以为发了，用户什么都收不到。
     */
    suspend fun collectSentFiles(
        envelope: ToolEnvelope,
        sink: MutableList<ChatAttachmentEntity>,
    ) {
        if (envelope !is ToolEnvelope.Ok) return
        val obj = sentPayloadObject(envelope.payload) ?: return
        val now = System.currentTimeMillis()
        // ① 库内文件：引用
        val path = obj["sent"]?.let { (it as? JsonPrimitive)?.content }?.takeIf { it.isNotBlank() }
        if (path != null) {
            if (sink.any { it.relativePath == path }) return
            val name =
                obj["name"]
                    ?.let { (it as? JsonPrimitive)?.content }
                    .orEmpty()
                    .ifBlank { path.substringAfterLast('/') }
            val size = obj["size"]?.let { (it as? JsonPrimitive)?.content?.toLongOrNull() } ?: 0L
            sink +=
                ChatAttachmentEntity(
                    messageId = 0,
                    kind = ChatAttachment.Kind.columnOf(ChatAttachment.Kind.of(name, null)),
                    source = ChatAttachmentEntity.SOURCE_CABINET,
                    relativePath = path,
                    name = name,
                    size = size,
                    createdAt = now,
                )
            return
        }
        // ② AI 生成的文件：落一份到聊天私有目录
        val content = obj["sent_content"]?.let { (it as? JsonPrimitive)?.content } ?: return
        val rawName = obj["sent_name"]?.let { (it as? JsonPrimitive)?.content }.orEmpty()
        val name = rawName.ifBlank { "ai-file.txt" }
        val extension = name.substringAfterLast('.', "")
        val localName = attachmentStore.save(content.toByteArray(Charsets.UTF_8), extension) ?: return
        sink +=
            ChatAttachmentEntity(
                messageId = 0,
                kind = ChatAttachment.Kind.columnOf(ChatAttachment.Kind.of(name, null)),
                source = ChatAttachmentEntity.SOURCE_LOCAL,
                localName = localName,
                name = name,
                size = content.toByteArray(Charsets.UTF_8).size.toLong(),
                createdAt = now,
            )
    }

    /**
     * 一条用户消息的视觉输入：图片 + PDF 渲染出来的页。
     *
     * ### 为什么 PDF 要渲染成图
     * 这个应用说 OpenAI 兼容的 `chat/completions`，该协议里没有「文档」块
     * （原生文件输入是另一条路，见 `AiRequest.fileParts` 的说明）。
     * 把前几页截成图交给能看图的模型，是**不改协议**就能读到 PDF 的办法。
     *
     * 上限 [MAX_VISION_IMAGES]：一次丢十几张图进去，上下文会被图吃掉，
     * 用户问一句「总结一下」就要付十几张图的 token。只取前几页并**如实告诉模型**
     * 看到的是哪几页（说明在 `describeForModel`）。
     */
    suspend fun visionInputsOf(rows: List<ChatAttachmentEntity>): List<ToolImage> =
        withContext(Dispatchers.IO) {
            val out = mutableListOf<ToolImage>()
            for (row in rows) {
                if (out.size >= MAX_VISION_IMAGES) break
                when {
                    row.kind == ChatAttachmentEntity.KIND_IMAGE -> {
                        val bytes = localBytesOf(row) ?: row.relativePath?.let { bytesOfCabinet(it) }
                        if (bytes != null && bytes.isNotEmpty()) {
                            out.add(ToolImage(bytes, row.mime ?: guessImageMime(bytes)))
                        }
                    }
                    isPdf(row) -> {
                        val file = fileOf(row) ?: continue
                        out.addAll(
                            PdfPageRenderer.render(
                                file = file,
                                maxPages = minOf(MAX_PDF_PAGES, MAX_VISION_IMAGES - out.size),
                            ),
                        )
                    }
                }
            }
            out
        }

    /** 本地附件的字节（两个目录都查，见 [localAttachmentFile]） */
    private fun localBytesOf(row: ChatAttachmentEntity): ByteArray? = row.localName?.let { name -> attachmentStore.readBytes(name) ?: imageStore.load(name) }

    /** 库内附件的字节（超过 [MAX_LOCAL_ATTACHMENT_BYTES] 的整块读入一律返回 null，避免 OOM） */
    private suspend fun bytesOfCabinet(relativePath: String): ByteArray? =
        withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { cabinetFiles.locate(relativePath)?.readBytesCapped() }.getOrNull()
        }

    /** 本地附件文件：附件目录优先，其次图片目录。 */
    fun localAttachmentFile(name: String): java.io.File? = attachmentStore.file(name) ?: imageStore.file(name)

    /** 附件的磁盘文件（本地或库内） */
    private suspend fun fileOf(row: ChatAttachmentEntity): java.io.File? =
        row.localName?.let(::localAttachmentFile)
            ?: row.relativePath?.let { cabinetFiles.locate(it) }

    private fun isPdf(row: ChatAttachmentEntity): Boolean = row.name.endsWith(".pdf", ignoreCase = true) || row.mime == "application/pdf"

    /**
     * 文本类附件的正文（截断到 [TEXT_INLINE_BYTES]）。
     *
     * 发送那一刻就把正文取下来存进附件行：之后每轮装配请求都直接用，
     * 不再读盘、不再猜编码（见 `ChatAttachmentEntity.text` 的说明）。
     */
    suspend fun extractText(
        row: ChatAttachmentEntity,
        out: OutgoingAttachment,
    ): String? {
        if (!isTextish(row.name, row.mime)) return null
        // 只需要前 TEXT_INLINE_BYTES 字节：不能为了截取 64KB 先把整个文件（可能几百 MB）读进内存。
        val capped =
            when (out) {
                is OutgoingAttachment.Bytes -> if (out.bytes.size <= TEXT_INLINE_BYTES) out.bytes else out.bytes.copyOf(TEXT_INLINE_BYTES)
                is OutgoingAttachment.Cabinet -> readCabinetHead(out.relativePath, TEXT_INLINE_BYTES.toLong())
            } ?: return null
        val text =
            runCatching {
                com.dhhxfggg.pjm.domain.reader.TextDecoding
                    .decode(capped)
            }.getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?: return null
        return if (capped.size <= TEXT_INLINE_BYTES) text else text + TRUNCATED_MARK
    }

    /** 只读文件开头最多 [limit] 字节（文本内联用，避免整本大书整个读入内存） */
    private suspend fun readCabinetHead(
        relativePath: String,
        limit: Long,
    ): ByteArray? =
        withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val file = cabinetFiles.locate(relativePath) ?: return@runCatching null
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                var total = 0L
                file.inputStream().use { input ->
                    while (total < limit) {
                        val n = input.read(buffer, 0, minOf(buffer.size.toLong(), limit - total).toInt())
                        if (n <= 0) break
                        out.write(buffer, 0, n)
                        total += n
                    }
                }
                out.toByteArray()
            }.getOrNull()
        }

    /**
     * 把一份本地字节落盘，返回文件名；失败返回 null。
     *
     * 扩展名从展示名里取：查看器按后缀决定用哪个界面打开，
     * 统一写成 `.bin` 会让 PDF、压缩包全部退化成「不支持预览」。
     */
    fun persistBytes(out: OutgoingAttachment.Bytes): String? = attachmentStore.save(out.bytes, out.displayName.substringAfterLast('.', ""))

    /**
     * 待落库的附件 → 数据库行。
     *
     * `messageId` 留 0：真实 id 由 [ChatDao.insertUserMessage] 在同一个事务里填，
     * 这里拿不到也不该猜。
     */
    fun OutgoingAttachment.toRow(
        localName: String?,
        createdAt: Long,
    ): ChatAttachmentEntity =
        when (this) {
            is OutgoingAttachment.Cabinet ->
                ChatAttachmentEntity(
                    messageId = 0,
                    kind = ChatAttachment.Kind.columnOf(ChatAttachment.Kind.of(displayName, mime)),
                    source = ChatAttachmentEntity.SOURCE_CABINET,
                    relativePath = relativePath,
                    name = displayName,
                    size = size,
                    mime = mime,
                    createdAt = createdAt,
                )
            is OutgoingAttachment.Bytes ->
                ChatAttachmentEntity(
                    messageId = 0,
                    kind = ChatAttachment.Kind.columnOf(ChatAttachment.Kind.of(displayName, mime)),
                    source = ChatAttachmentEntity.SOURCE_LOCAL,
                    localName = localName,
                    name = displayName,
                    size = bytes.size.toLong(),
                    mime = mime,
                    createdAt = createdAt,
                )
        }

    /**
     * 一条用户消息在**请求里**的样子：正文 + 附件说明。
     *
     * ### 为什么附件说明不写进数据库的 content
     * 气泡里要显示的是用户说的话，不是「[附件] 猫.jpg（库内路径 …）」这种系统语言。
     * 但模型必须知道用户发了什么，所以说明只在装配请求时拼上。
     *
     * ### 为什么必须是同一个函数
     * 有图时拿到的正文要作为 `inputText` 单独发，而 history 里那条提问是
     * 另一条路径拼出来的（从库里读回来再拼）。两边拼法只要差一个字符，
     * `RemoteAiProvider` 里「本轮提问在 history 里的副本」就认不出来，
     * 模型会收到两遍同样的问题。所以两处都调这一个函数。
     */
    fun userContentWithAttachments(
        content: String,
        rows: List<ChatAttachmentEntity>,
    ): String {
        val notes = attachmentNotes(rows) ?: return ContextManager.clip(content)
        // 正文先按同一条规则裁剪再拼说明：`toMessage()` 那边也是「裁剪后再拼」。
        // 两边裁剪位置只要不同，拼出来的字符串就不相等，
        // 而「有图时本轮提问在 history 里的副本」正是靠字符串相等来认的。
        val body = ContextManager.clip(content)
        return if (body.isBlank()) notes else body + "\n\n" + notes
    }

    /** 一组附件在请求里的说明；没有可说的附件（空列表/读不到路径）时返回 null */
    fun attachmentNotes(rows: List<ChatAttachmentEntity>): String? =
        rows
            .mapNotNull { it.describeForModel() }
            .takeIf { it.isNotEmpty() }
            ?.joinToString("\n")

    /**
     * 附件在请求里怎么描述 —— **只给看着有用的信息**。
     *
     * ### 三种情况说的是三种事实，不能混
     * 1. **正文已经给出**（文本类）：直接附上内容，并说清有没有截断。
     * 2. **图已经给出**（图片、PDF 渲染页）：告诉模型「你看到的图就是它」，
     *    否则它会以为自己只知道文件名，然后要求用户再发一次。
     * 3. **内容没给**（视频、压缩包、Word 等）：明说读不到。
     *    假装能看到的话，模型会编一段「我看到这个视频里……」的回答。
     *
     * 资源柜来源额外给出库内路径：工具契约是隐性契约
     * （`read_cabinet_file` 收的是同一个 path），写错一个字模型就查不到。
     */
    private fun ChatAttachmentEntity.describeForModel(): String? {
        val body =
            text?.takeIf { it.isNotBlank() }?.let { content ->
                "[附件] $name（文本文件，${formatSizeForModel(size)}，内容如下）：\n```\n$content\n```"
            }
        if (body != null) return body
        val path = relativePath
        return when {
            kind == ChatAttachmentEntity.KIND_IMAGE ->
                if (path != null) {
                    "[附件] $name（资源柜里的图片，库内路径：$path；这张图已经随消息发给你，你可以直接看到）"
                } else {
                    "[附件] $name（图片已随这条消息发给你，你可以直接看到）"
                }
            isPdf(this) ->
                "[附件] $name（PDF，${formatSizeForModel(size)}）：" +
                    "已把前 $MAX_PDF_PAGES 页渲染成图片随消息发给你，" +
                    "你看到的是**页面的图像**，后面的页没有给。"
            path != null &&
                kind == ChatAttachmentEntity.KIND_FILE ->
                "[附件] $name（资源柜里的文件，库内路径：$path，${formatSizeForModel(size)}；" +
                    "要读内容请调用 read_cabinet_file）"
            path != null ->
                "[附件] $name（资源柜里的文件，库内路径：$path，${formatSizeForModel(size)}）"
            else ->
                "[附件] $name（${formatSizeForModel(size)}）。" +
                    "它的内容没有随消息发给你，你无法直接读取。" +
                    "如果用户需要你分析它，请说明需要先把它放进资源柜。"
        }
    }

    /** 附件大小的人话（给模型看的，不追求精度） */
    private fun formatSizeForModel(bytes: Long): String =
        when {
            bytes <= 0L -> "大小未知"
            bytes < 1024L -> "$bytes 字节"
            bytes < 1024L * 1024L -> "${bytes / 1024} KB"
            bytes < 1024L * 1024L * 1024L -> "${bytes / (1024L * 1024L)} MB"
            else -> "${bytes / (1024L * 1024L * 1024L)} GB"
        }

    /**
     * 是不是「有可读正文」的文件。
     *
     * 判定看**扩展名或 MIME**：系统选择器给的 MIME 有时是
     * `application/octet-stream`（伪装的 txt、或没有类型的代码文件），
     * 只认 MIME 会把这些当成二进制；反过来只认扩展名，
     * 相册里那种没有后缀的文本文件又会被漏掉。两条都试。
     */
    private fun isTextish(
        name: String,
        mime: String?,
    ): Boolean {
        if (com.dhhxfggg.pjm.domain.util.FileUtils
                .isTextFile(name)
        ) {
            return true
        }
        val m = mime?.lowercase() ?: return false
        return m.startsWith("text/") || m == "application/json" || m == "application/xml"
    }
}
