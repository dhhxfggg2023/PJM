package com.dhhxfggg.pjm.debug

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.dhhxfggg.pjm.MainApplication
import com.dhhxfggg.pjm.data.model.ChatAttachmentEntity
import com.dhhxfggg.pjm.data.model.ChatMessageEntity
import com.dhhxfggg.pjm.data.model.ChatSessionEntity
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.PjmLogger
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.UUID

/**
 * **只在调试版存在**：内置一段覆盖全部消息形态的模拟对话。
 *
 * ### 为什么要有它
 * 聊天页的渲染分支很多：纯文字、Markdown（代码块/表格/列表/链接）、思考过程、
 * 工具回执（成功/被拒/出错）、图片、视频、音频、普通文件、一条消息多个附件、
 * 附件已失效、token 用量行。每一种都只在自己那种数据下才出现 ——
 * 靠人手动造数据，结果是「只测了顺手的那两种」。
 *
 * 这段代码一次把全部形态写进数据库，打开聊天页就能逐条看到真实渲染结果，
 * 不需要连模型、不需要手动点。
 *
 * ### 为什么它不进 main 源码集
 * 与 [DebugSampleSeeder] 同一条理由：这是开发脚手架，不是产品功能。
 * `src/release` 里有同名空实现，正式包里既没有这段代码、也没有它造的数据。
 *
 * ### 为什么走真实的数据层（DAO + 真实落盘文件）
 * 直接往界面塞假数据只能验证「排版」，验证不了「点开能不能看」。
 * 这里造的是**真的**聊天行、真的附件行、真的磁盘文件 ——
 * 点开图片会走真实查看器，点开会话会走真实回读，附件失效也是真的失效。
 */
internal object DebugChatSimulator {
    private const val TAG = "DebugChatSimulator"

    /** 只灌一次的标记：每次启动都灌会让会话列表无限增长 */
    private const val PREFS = "debug_chat_sim"
    private const val KEY_DONE = "seeded_v3"

    /** 会话标题：一眼能认出这是模拟数据，不会和真实对话混在一起 */
    const val SESSION_TITLE = "【模拟】全部消息形态"

    /** 附件演示用的两个素材（与 `src/debug/assets/samples/` 里的文件名一致） */
    private const val SAMPLE_PDF = "演示文档.pdf"
    private const val SAMPLE_AUDIO = "演示音频.wav"

    /** 「AI 生成的文件」演示内容：真实 Markdown，点开能在文本阅读器里读 */
    private val GENERATED_FILE_TEXT =
        """
        # PJM 要点整理（调试版生成）

        这份文件是**模拟对话里的 AI 生成**的，用来验证「AI 把文件发给用户」这条路。

        ## 它验证了什么

        - 生成的文件会落一份到聊天私有目录，点开会进文本阅读器；
        - 库里已有的文件只发链接，不复制字节；
        - 两种附件在同一套气泡里显示，样式一致。

        ## 与库内附件的区别

        | 来源 | 存储 | 删聊天后 |
        |---|---|---|
        | 库内文件 | 只存库内路径（链接） | 库里的文件还在 |
        | AI 生成 / 相册 | 聊天私有目录一份字节 | 一起删掉 |
        """.trimIndent()

    /**
     * 第一次启动时灌入；之后不再重复。
     *
     * @return 是否真的灌了
     */
    suspend fun seedOnce(context: Context): Boolean =
        withContext(Dispatchers.IO) {
            val app = context.applicationContext
            val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (prefs.getBoolean(KEY_DONE, false)) return@withContext false
            val ok =
                runCatching { seed(app) }.getOrElse {
                    PjmLogger.w(TAG, "模拟对话写入失败", it)
                    false
                }
            if (ok) prefs.edit().putBoolean(KEY_DONE, true).apply()
            ok
        }

    private suspend fun seed(app: Context): Boolean {
        val entry = EntryPointAccessors.fromApplication(app, MainApplication.MainAppEntryPoint::class.java)
        val chatDao = entry.chatDao()
        val attachmentStore = entry.chatAttachmentStore()
        val fileDao = entry.fileDao()

        // 先把上一次生成的模拟会话清掉：改了标记版本再进来（比如新增了示例素材）时，
        // 旧的模拟会话应该被替换，而不是在列表里越堆越多。
        chatDao.allSessions().filter { it.title == SESSION_TITLE }.forEach { chatDao.deleteSession(it.id) }

        // 附件演示需要库里有 PDF 与音频：素材只在调试包里，缺哪个补哪个。
        // 库是空的时候连整套示例一起灌：否则「库内图片/视频附件」那几条演示
        // 会因为库里没东西而被跳过，看的人以为这些形态没做。
        val libraryEmpty =
            runCatching { fileDao.getCountByCategory(CabinetManager.CAT_IMAGES) }.getOrDefault(0) == 0
        if (libraryEmpty) DebugSampleSeeder.seed(app)
        DebugSampleSeeder.seedMissing(app, listOf(SAMPLE_PDF, SAMPLE_AUDIO))

        val now = System.currentTimeMillis()
        val sessionId = UUID.randomUUID().toString()
        chatDao.insertSession(
            ChatSessionEntity(
                id = sessionId,
                title = SESSION_TITLE,
                createdAt = now,
                updatedAt = now,
            ),
        )

        // 库里的真实文件：按分类挑，挑不到就跳过那一条
        // （用户没跑过「填充示例数据」时库里是空的，这时附件演示只保留本地图）
        val images = fileDao.getFilesByCategoryOnce(CabinetManager.CAT_IMAGES)
        val videos = fileDao.getFilesByCategoryOnce(CabinetManager.CAT_VIDEOS)
        val audios = fileDao.getFilesByCategoryOnce(CabinetManager.CAT_AUDIOS)
        val others = fileDao.getFilesByCategoryOnce(CabinetManager.CAT_OTHERS)
        val pdf = others.firstOrNull { it.name.endsWith(".pdf", ignoreCase = true) }
        val audio = audios.firstOrNull()
        val video = videos.firstOrNull()
        val cabinetImage = images.firstOrNull()

        var order = 0L

        fun nextTime(): Long = now + (order++) * 1000L

        suspend fun addUser(
            text: String,
            attachments: List<ChatAttachmentEntity> = emptyList(),
        ): Long {
            val id =
                chatDao.insertUserMessage(
                    message = ChatMessageEntity(sessionId = sessionId, role = "user", content = text, createdAt = nextTime()),
                    attachments = attachments,
                )
            return id
        }

        suspend fun addAssistant(
            text: String,
            reasoning: String? = null,
            promptTokens: Int = 0,
            completionTokens: Int = 0,
            reasoningTokens: Int = 0,
            cachedTokens: Int = 0,
            contextTokens: Int = 0,
            rounds: Int = 1,
        ) {
            chatDao.insertMessage(
                ChatMessageEntity(
                    sessionId = sessionId,
                    role = "assistant",
                    content = text,
                    createdAt = nextTime(),
                    reasoning = reasoning,
                    promptTokens = promptTokens,
                    completionTokens = completionTokens,
                    reasoningTokens = reasoningTokens,
                    cachedTokens = cachedTokens,
                    contextTokens = contextTokens,
                    requestRounds = rounds,
                ),
            )
        }

        suspend fun addTool(
            name: String,
            content: String,
            status: String,
        ) {
            chatDao.insertMessage(
                ChatMessageEntity(
                    sessionId = sessionId,
                    role = "tool",
                    content = content,
                    createdAt = nextTime(),
                    toolName = name,
                    toolStatus = status,
                    toolCallId = "call_" + UUID.randomUUID().toString().take(8),
                ),
            )
        }

        fun cabinetRow(
            entity: FileEntity,
            kind: String,
        ) = ChatAttachmentEntity(
            messageId = 0,
            kind = kind,
            source = ChatAttachmentEntity.SOURCE_CABINET,
            relativePath = entity.relativePath,
            name = entity.name,
            size = entity.size,
            mime = null,
            durationMs = 0,
            createdAt = nextTime(),
        )

        // ---------- 1. 纯文字 ----------
        addUser("先在本地把这条路走通：你现在能看到我库里有什么吗？")
        addAssistant(
            text =
                "先说明一下现在的状态：**权限默认全关**，所以我现在看不到你的资源柜。" +
                    "\n\n要让我干活，去「设置 → AI 助手 → 授权范围」把对应那一档打开：" +
                    "\n\n| 我想让你做的事 | 需要打开的档位 |" +
                    "\n|---|---|" +
                    "\n| 看库里有什么 | 读取你的数据 |" +
                    "\n| 改文件名 / 改设置 | 修改数据 |" +
                    "\n| 删文件 | 删除文件（只有「每次询问」和「拒绝」） |" +
                    "\n| 查网上的资料 | 联网 |" +
                    "\n\n打开之后，我每次动手前会按那一档的规则来：允许就直接做，每次询问就先弹一张卡片问你。",
            reasoning =
                "用户问的是我能不能看到库。这是权限问题，不是技术问题。" +
                    "先把默认状态讲清楚，再给一张对照表，比让他去翻设置页更快。",
            promptTokens = 1830,
            completionTokens = 226,
            reasoningTokens = 142,
            cachedTokens = 1024,
            contextTokens = 1830,
        )

        // ---------- 2. Markdown 全形态 ----------
        addUser("把你会渲染的格式都给我来一遍")
        addAssistant(
            text =
                "## 标题与列表" +
                    "\n\n- 无序项一" +
                    "\n- 无序项二" +
                    "\n  1. 嵌套有序项" +
                    "\n  2. 再来一个" +
                    "\n\n> 引用块：用来引用文件里的原文。" +
                    "\n\n### 代码块" +
                    "\n\n```kotlin" +
                    "\nfun greet(name: String): String =" +
                    "\n    \"你好，\$name\"  // 反引号与 \$ 都要原样显示" +
                    "\n```" +
                    "\n\n### 表格" +
                    "\n\n| 分类 | 数量 | 占用 |" +
                    "\n|---:|---:|---:|" +
                    "\n| 图片 | 128 | 42.6 MB |" +
                    "\n| 视频 | 12 | 1.2 GB |" +
                    "\n| 音频 | 34 | 180 MB |" +
                    "\n\n### 行内格式" +
                    "\n\n**粗体**、*斜体*、`行内代码`、~~删除线~~，还有一条外部链接 [PJM 仓库](https://github.com/dhhxfggg/PJM)。" +
                    "\n\n### 分隔线" +
                    "\n\n---" +
                    "\n\n以上就是全部常见形态。点代码块右上角可以复制。",
            promptTokens = 2140,
            completionTokens = 402,
            contextTokens = 2140,
        )

        // ---------- 3. 工具回执：成功 / 被拒 / 出错 ----------
        addUser("列一下我库里有什么，再试一次删文件")
        addAssistant("我先查一下清单。", contextTokens = 2600, promptTokens = 2600, completionTokens = 18)
        addTool(
            name = "list_cabinet",
            content = "{\"total\":3,\"items\":[{\"name\":\"样张-1.png\",\"category\":\"images\"},{\"name\":\"购物清单.txt\",\"category\":\"texts\"}]}",
            status = "ok",
        )
        addTool(
            name = "delete_cabinet_file",
            content = "{\"error\":\"当前设置不允许 AI 删除数据。可在设置里开启。\"}",
            status = "denied",
        )
        addTool(
            name = "read_cabinet_file",
            content = "{\"error\":\"文件在磁盘上不存在（可能已被外部删除）。\"}",
            status = "error",
        )
        addAssistant(
            "清单拿到了：库里目前有 3 个文件。删除那一项被你的授权挡住了（我没有权限，这是正常的），" +
                "读文件那一次是因为对应文件已经不在磁盘上 —— 这两条失败的原因完全不同，所以我在回执上分开标了。",
            promptTokens = 3120,
            completionTokens = 96,
            contextTokens = 3120,
            rounds = 3,
        )

        // ---------- 4. 相册图（本地字节，真实落盘） ----------
        val localImage = runCatching { makeSampleJpeg(app) }.getOrNull()
        val localName = localImage?.let { attachmentStore.save(it, "jpg") }
        addUser(
            text = "这张图里有什么？",
            attachments =
                listOf(
                    ChatAttachmentEntity(
                        messageId = 0,
                        kind = ChatAttachmentEntity.KIND_IMAGE,
                        source = ChatAttachmentEntity.SOURCE_LOCAL,
                        localName = localName,
                        name = "IMG_20261211_相册.jpg",
                        size = (localImage?.size ?: 0).toLong(),
                        mime = "image/jpeg",
                        createdAt = nextTime(),
                        text = null,
                    ),
                ),
        )
        addAssistant(
            "这是一张测试图：深色底、中间写着「PJM 附件演示」。图片是**真的落盘**的那一份，" +
                "点一下会进全屏查看器，双指可以缩放。",
            promptTokens = 3380,
            completionTokens = 74,
            contextTokens = 3380,
        )

        // ---------- 5. 库内图片 ----------
        if (cabinetImage != null) {
            addUser(
                text = "这张是库里的（只记引用，不复制）",
                attachments = listOf(cabinetRow(cabinetImage, ChatAttachmentEntity.KIND_IMAGE)),
            )
            addAssistant(
                "收到。库里的文件我只记路径：删掉这段聊天**不会**动到库里那份，" +
                    "点开也是直接读磁盘上的原件，没有复制、没有下载。",
                promptTokens = 3600,
                completionTokens = 62,
                contextTokens = 3620,
            )
        }

        // ---------- 6. 视频 ----------
        if (video != null) {
            addUser(
                text = "这个视频多长？",
                attachments = listOf(cabinetRow(video, ChatAttachmentEntity.KIND_VIDEO)),
            )
            addAssistant(
                "视频封面上有播放键和时长角标，点开是全屏播放器（进度、音量、亮度手势都在里面）。" +
                    "时长要等播放器打开才准，我这里先不猜。",
                promptTokens = 3720,
                completionTokens = 58,
                contextTokens = 3740,
            )
        }

        // ---------- 7. 音频（气泡内直接播） ----------
        if (audio != null) {
            addUser(
                text = "这段音频你听一下",
                attachments = listOf(cabinetRow(audio, ChatAttachmentEntity.KIND_AUDIO)),
            )
            addAssistant(
                "音频那条气泡里就有播放键，**不用离开聊天**就能听；右边那个小按钮才进完整播放器（歌词、倍速、队列）。",
                promptTokens = 3810,
                completionTokens = 54,
                contextTokens = 3830,
            )
        }

        // ---------- 8. 一条消息多个附件 + PDF ----------
        val multi = mutableListOf<ChatAttachmentEntity>()
        cabinetImage?.let { multi += cabinetRow(it, ChatAttachmentEntity.KIND_IMAGE) }
        pdf?.let { multi += cabinetRow(it, ChatAttachmentEntity.KIND_FILE) }
        others
            .firstOrNull { it.name.endsWith(".zip", ignoreCase = true) }
            ?.let { multi += cabinetRow(it, ChatAttachmentEntity.KIND_FILE) }
        if (multi.isNotEmpty()) {
            addUser(text = "这几份一起看", attachments = multi)
            addAssistant(
                "一条消息带了 ${multi.size} 个附件：图片、PDF、压缩包各一个。" +
                    "\n\nPDF 我读的方式是**把前几页渲染成图片**交给模型（这个协议里没有文档块）；" +
                    "压缩包只有目录能列，内容要解出来才能读 —— 这一点我不会假装看得到。",
                promptTokens = 3980,
                completionTokens = 88,
                contextTokens = 4020,
            )
        }

        // ---------- 9. 失效附件 ----------
        addUser(
            text = "这个文件还能打开吗？",
            attachments =
                listOf(
                    ChatAttachmentEntity(
                        messageId = 0,
                        kind = ChatAttachmentEntity.KIND_FILE,
                        source = ChatAttachmentEntity.SOURCE_CABINET,
                        // 指向一个库里不存在的路径：让「附件已失效」这一支真的出现
                        relativePath = "others/not-a-real-file.pjm-gone",
                        name = "已经被删掉的报告.pdf",
                        size = 1024L * 1024L * 2,
                        mime = "application/pdf",
                        createdAt = nextTime(),
                    ),
                ),
        )
        addAssistant(
            "那个文件已经不在库里了 —— 气泡上会显示「文件已失效」，并且点不开。" +
                "这是故意的：画成一张正常的卡片但点不动，你会以为是界面坏了。",
            promptTokens = 4210,
            completionTokens = 66,
            contextTokens = 4250,
        )

        // ---------- 10. AI 发给用户的文件（库内引用 + 它自己生成的文件） ----------
        if (cabinetImage != null) {
            addUser("把库里那张样张发我看看")
            chatDao.replaceMessagesFromWithAttachments(
                sessionId = sessionId,
                fromId = 0L,
                message =
                    ChatMessageEntity(
                        sessionId = sessionId,
                        role = "assistant",
                        content =
                            "给你，就是这张。它是**库里的那一份**，我只发了一条链接，" +
                                "没有复制字节 —— 你在聊天里点开看到的和库里点开是同一个文件。",
                        createdAt = nextTime(),
                        promptTokens = 4520,
                        completionTokens = 62,
                        contextTokens = 4560,
                    ),
                attachments =
                    listOf(
                        cabinetRow(cabinetImage, ChatAttachmentEntity.KIND_IMAGE).copy(
                            messageId = 0,
                            createdAt = nextTime(),
                        ),
                    ),
            )
        }

        // AI 自己生成的文件：这类东西库里没有，必须落一份真实文件才发得出去
        val generated = GENERATED_FILE_TEXT
        val generatedName = attachmentStore.save(generated.toByteArray(Charsets.UTF_8), "md")
        addUser("把刚才那些要点整理成一份 markdown 发我")
        chatDao.replaceMessagesFromWithAttachments(
            sessionId = sessionId,
            fromId = 0L,
            message =
                ChatMessageEntity(
                    sessionId = sessionId,
                    role = "assistant",
                    content =
                        "整理好了，见下面附件。它是**新生成的文件**（库里没有），" +
                            "所以确实落在聊天私有目录里一份；点开会用文本阅读器打开。",
                    createdAt = nextTime(),
                    promptTokens = 4780,
                    completionTokens = 118,
                    contextTokens = 4820,
                ),
            attachments =
                listOf(
                    ChatAttachmentEntity(
                        messageId = 0,
                        kind = ChatAttachmentEntity.KIND_FILE,
                        source = ChatAttachmentEntity.SOURCE_LOCAL,
                        localName = generatedName,
                        name = "PJM-要点整理.md",
                        size = generated.toByteArray(Charsets.UTF_8).size.toLong(),
                        mime = "text/markdown",
                        createdAt = nextTime(),
                    ),
                ),
        )

        // ---------- 11. 纯附件、没有文字 ----------
        if (localImage != null) {
            val secondName = attachmentStore.save(localImage, "jpg")
            addUser(
                text = "",
                attachments =
                    listOf(
                        ChatAttachmentEntity(
                            messageId = 0,
                            kind = ChatAttachmentEntity.KIND_IMAGE,
                            source = ChatAttachmentEntity.SOURCE_LOCAL,
                            localName = secondName,
                            name = "IMG_20261211_无文字.jpg",
                            size = localImage.size.toLong(),
                            mime = "image/jpeg",
                            createdAt = nextTime(),
                        ),
                    ),
            )
            addAssistant(
                "这条消息只有图、没有文字 —— 这是合法用法（拍张照直接问）。" +
                    "会话列表里的标题会用附件名，不会变成一排「图片」分不清谁是谁。",
                promptTokens = 4380,
                completionTokens = 60,
                contextTokens = 4400,
            )
        }

        chatDao.touchSession(sessionId, nextTime())
        PjmLogger.i(TAG, "模拟对话已写入")
        return true
    }

    /**
     * 造一张能看的测试图。
     *
     * 用 [Bitmap] 画而不是塞一个 1×1 像素：缩略图、全屏查看器、缩放都要求
     * 有真实尺寸，一个 1×1 的图会让「点开看」这一路看起来像坏了。
     */
    private fun makeSampleJpeg(context: Context): ByteArray {
        val width = 1080
        val height = 720
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.rgb(18, 24, 32))
        val title =
            Paint().apply {
                color = Color.rgb(126, 200, 255)
                textSize = 72f
                isAntiAlias = true
            }
        val body =
            Paint().apply {
                color = Color.rgb(220, 232, 240)
                textSize = 40f
                isAntiAlias = true
            }
        canvas.drawText("PJM 附件演示", 120f, 320f, title)
        canvas.drawText("这张图由调试版生成，用来验证图片附件", 120f, 400f, body)
        canvas.drawText("点一下应该能全屏打开并缩放", 120f, 460f, body)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
        bitmap.recycle()
        return out.toByteArray()
    }
}
