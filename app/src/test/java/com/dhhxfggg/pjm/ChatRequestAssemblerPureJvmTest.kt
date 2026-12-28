package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.data.db.ChatRequestSnapshot
import com.dhhxfggg.pjm.data.model.ChatAttachmentEntity
import com.dhhxfggg.pjm.data.model.ChatMessageEntity
import com.dhhxfggg.pjm.data.model.ChatSessionEntity
import com.dhhxfggg.pjm.domain.ai.AiMessage
import com.dhhxfggg.pjm.domain.ai.AiPersona
import com.dhhxfggg.pjm.domain.ai.AiTask
import com.dhhxfggg.pjm.domain.ai.AiToolCall
import com.dhhxfggg.pjm.domain.ai.AiTurn
import com.dhhxfggg.pjm.domain.ai.ChatContextBudget
import com.dhhxfggg.pjm.domain.ai.ChatContextProvider
import com.dhhxfggg.pjm.domain.ai.ChatRequestAssembler
import com.dhhxfggg.pjm.domain.ai.ChatService
import com.dhhxfggg.pjm.domain.ai.RepeatStreak
import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.ai.ToolImage
import com.dhhxfggg.pjm.domain.ai.digest.SessionDigest
import com.dhhxfggg.pjm.domain.ai.mood.MoodState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** ChatRequestAssembler 的装配契约（纯 JVM：通过协作者 lambda 提供快照/摘要/人格/上下文块）。 */
class ChatRequestAssemblerPureJvmTest {
    private data class Harness(
        val snapshot: ChatRequestSnapshot = ChatRequestSnapshot(null, emptyList(), emptyList()),
        val digest: SessionDigest? = null,
        val persona: AiPersona = AiPersona.EMPTY,
        val blocks: List<String> = emptyList(),
        val notes: (List<ChatAttachmentEntity>) -> String? = { rows -> rows.joinToString(",") { it.name } },
    ) {
        var snapshotCalls = 0
        var snapshotLimit = -1
        var digestCalls = 0
        var cueSeen: String? = null
        var personaIdSeen: String? = null

        val assembler =
            ChatRequestAssembler(
                loadSnapshot = { _, limit ->
                    snapshotCalls++
                    snapshotLimit = limit
                    snapshot
                },
                loadDigest = { _ ->
                    digestCalls++
                    digest
                },
                resolvePersona = { id ->
                    personaIdSeen = id
                    persona
                },
                loadContextBlocks = { cue ->
                    cueSeen = cue
                    blocks
                },
                injectContext = { messages, dynamicBlocks -> ChatContextProvider.injectInto(messages, dynamicBlocks) },
                attachmentNotes = notes,
            )
    }

    private fun user(
        id: Long,
        content: String,
        sessionId: String = "s",
    ) = ChatMessageEntity(id = id, sessionId = sessionId, role = ChatService.ROLE_USER, content = content, createdAt = id)

    private fun assistant(
        id: Long,
        content: String,
        reasoning: String? = null,
    ) = ChatMessageEntity(id = id, sessionId = "s", role = ChatService.ROLE_ASSISTANT, content = content, createdAt = id, reasoning = reasoning)

    private fun tool(
        id: Long,
        content: String,
        callId: String? = "c1",
    ) = ChatMessageEntity(id = id, sessionId = "s", role = ChatService.ROLE_TOOL, content = content, createdAt = id, toolCallId = callId, toolName = "read")

    private fun attachment(
        id: Long,
        messageId: Long,
        name: String,
        remoteFileId: String? = null,
    ) = ChatAttachmentEntity(id = id, messageId = messageId, kind = "file", source = ChatAttachmentEntity.SOURCE_LOCAL, localName = name, name = name, mime = "text/plain", remoteFileId = remoteFileId)

    @Test
    fun buildsRequestFromSnapshotInAscendingOrderWithDigestPersonaAndContext() =
        runBlocking {
            val h =
                Harness(
                    snapshot =
                        ChatRequestSnapshot(
                            session = ChatSessionEntity(id = "s", title = "t", createdAt = 1, updatedAt = 1, personaId = "p1"),
                            // 数据库倒序返回，装配器要翻成时间正序；id=1 被摘要覆盖
                            messages = listOf(user(3, "最新问题"), assistant(2, "回答"), user(1, "早先问题")),
                            attachments = listOf(attachment(1, 1, "a.txt", "file-1")),
                        ),
                    digest = SessionDigest("前情提要", coveredThroughId = 1L, coveredTurns = 1, updatedAt = 10L),
                    persona = AiPersona(id = "p1", prompt = " 说话简洁 "),
                    blocks = listOf("记忆块", "  ", "知识块"),
                )
            val streak = RepeatStreak()
            repeat(3) { streak.observe(AiToolCall(name = "same", arguments = "{}")) }
            val request =
                h.assembler.build(
                    "s",
                    streak = streak,
                    mood = MoodState("疲惫", "安慰", 0.8, System.currentTimeMillis()),
                )
            assertEquals(AiTask.QA, request.task)
            assertEquals(200, h.snapshotLimit)
            assertEquals(1, h.snapshotCalls)
            assertEquals(1, h.digestCalls)
            assertEquals("p1", h.personaIdSeen)
            assertEquals("最新问题", h.cueSeen)
            assertTrue("system 必须包含固定基础提示", request.prompt.startsWith(ChatService.SYSTEM_PROMPT))
            assertTrue("system 必须包含工具边界声明", request.prompt.contains("工具数据边界"))
            assertTrue("persona 必须拼到 system 末尾", request.prompt.endsWith("## 说话风格与约束\n说话简洁"))
            assertEquals(1, request.history.count { it.content.startsWith(ChatService.DIGEST_HEADER) })
            assertTrue(request.history.any { it.content == ChatService.DIGEST_HEADER + "前情提要" })
            val nonDigest = request.history.filterNot { it.content.startsWith(ChatService.DIGEST_HEADER) }
            assertEquals(listOf("assistant", "user"), nonDigest.map { it.role })
            assertEquals("回答", nonDigest[0].content)
            assertTrue("记忆/知识/语气/重复提醒应追加在本轮 user 消息尾部", nonDigest[1].content.startsWith("最新问题\n\n"))
            assertTrue(nonDigest[1].content.contains("记忆块"))
            assertTrue(nonDigest[1].content.contains("知识块"))
            assertTrue(nonDigest[1].content.contains("【推断的语气】疲惫"))
            assertTrue(nonDigest[1].content.contains("连续 3 次"))
            assertFalse("空白块不得混入", nonDigest[1].content.contains("\n\n \n\n"))
            assertFalse("动态块不进 system", request.prompt.contains("记忆块"))
            assertFalse("动态块不进 system", request.prompt.contains("连续"))
            assertNull(request.inputText)
        }

    @Test
    fun digestCoveredThroughAndBeforeIdAndExcludeIdsShapeTheMessageList() =
        runBlocking {
            val h =
                Harness(
                    snapshot = ChatRequestSnapshot(null, listOf(user(4, "四"), assistant(3, "三"), user(2, "二"), assistant(1, "一")), emptyList()),
                    digest = SessionDigest("摘要", coveredThroughId = 2L, coveredTurns = 1, updatedAt = 1L),
                )
            val request = h.assembler.build("s", beforeId = 4L, excludeIds = setOf(3L))
            // beforeId 去掉 4；excludeIds 去掉 3；摘要覆盖 id<=2；只剩摘要消息
            assertEquals(listOf(ChatService.DIGEST_HEADER + "摘要"), request.history.map { it.content })

            // beforeId 落在摘要已覆盖范围内（beforeId <= coveredThroughId）时，旧摘要丢弃、只重放 beforeId 之前的原始消息
            val h2 =
                Harness(
                    snapshot = ChatRequestSnapshot(null, listOf(user(4, "四"), user(3, "三"), user(2, "二")), emptyList()),
                    digest = SessionDigest("旧摘要", coveredThroughId = 3L, coveredTurns = 1, updatedAt = 1L),
                )
            val noDigest = h2.assembler.build("s", beforeId = 3L)
            assertFalse(noDigest.history.any { it.content.startsWith(ChatService.DIGEST_HEADER) })
            assertEquals(listOf("二"), noDigest.history.map { it.content })

            // 正常一轮（beforeId=0）仍使用摘要并丢弃已覆盖的消息
            assertEquals(
                listOf(ChatService.DIGEST_HEADER + "旧摘要", "四"),
                h2.assembler
                    .build("s")
                    .history
                    .map { it.content },
            )

            // 没有摘要时 excludeIds 直接作用于历史
            val h3 = Harness(snapshot = ChatRequestSnapshot(null, listOf(user(2, "保留"), assistant(1, "排除")), emptyList()))
            assertEquals(
                listOf("保留"),
                h3.assembler
                    .build("s", excludeIds = setOf(1L))
                    .history
                    .map { it.content },
            )
        }

    @Test
    fun attachmentsAddNotesAndFileIdsOnlyToMatchingUserMessages() =
        runBlocking {
            val attachments =
                listOf(
                    attachment(1, 1, "a.txt", "r1"),
                    attachment(2, 1, "b.txt", "r2"),
                    attachment(3, 1, "c.txt"),
                    attachment(4, 2, "d.txt", ""),
                    attachment(5, 9, "孤儿.txt", "r9"),
                )
            val h =
                Harness(
                    // DAO 返回最新在前：assistant(2) 比 user(1) 新
                    snapshot = ChatRequestSnapshot(null, listOf(assistant(2, "回答"), user(1, "带附件的问题")), attachments),
                    notes = { rows -> rows.joinToString("、") { it.name } },
                )
            val request = h.assembler.build("s")
            assertEquals(2, request.history.size)
            val userMsg = request.history[0]
            assertEquals("带附件的问题\n\na.txt、b.txt、c.txt", userMsg.content)
            assertEquals("只有非空 remoteFileId 进 fileIds", listOf("r1", "r2"), userMsg.fileIds)
            val assistantMsg = request.history[1]
            assertEquals("回答", assistantMsg.content)
            assertTrue("助手消息不拼附件说明也不带 fileIds", assistantMsg.fileIds.isEmpty())

            // 附件备注为 null 时不改变正文；空白正文时仅附件说明
            val h2 = Harness(snapshot = ChatRequestSnapshot(null, listOf(user(2, "原文")), emptyList()), notes = { null })
            assertEquals(
                "原文",
                h2.assembler
                    .build("s")
                    .history
                    .single()
                    .content,
            )
            // 空白正文不被 toMessage 替换为附件说明（与 toMessage 契约一致：空白保留原文）；非空正文拼接备注
            val h3 = Harness(snapshot = ChatRequestSnapshot(null, listOf(user(2, "  ")), emptyList()), notes = { "仅附件" })
            assertEquals(
                "  ",
                h3.assembler
                    .build("s")
                    .history
                    .single()
                    .content,
            )
            val withEmpty = Harness(snapshot = ChatRequestSnapshot(null, listOf(user(2, "原文")), listOf(attachment(1, 2, "a.txt"))), notes = { "说明" })
            assertEquals(
                "原文\n\n说明",
                withEmpty.assembler
                    .build("s")
                    .history
                    .single()
                    .content,
            )
            val noAttachment = Harness(snapshot = ChatRequestSnapshot(null, listOf(user(2, "原文")), emptyList()), notes = { "不应调用" })
            assertEquals(
                "原文",
                noAttachment.assembler
                    .build("s")
                    .history
                    .single()
                    .content,
            )
        }

    @Test
    fun historyBudgetCutsRowsOnlyWhenWindowIsDeclared() =
        runBlocking {
            val rows = (1..40).map { id -> if (id % 2 == 1) user(id.toLong(), "问题$id 内容较长用于消耗预算") else assistant(id.toLong(), "回答$id 内容较长用于消耗预算") }
            // DAO 最新在前：倒序取回，装配器内部 asReversed 恢复时间正序
            val h = Harness(snapshot = ChatRequestSnapshot(null, rows.asReversed(), emptyList()))
            val small = h.assembler.build("s", contextWindow = 200, contextBudget = ChatContextBudget.Mode.ECONOMY)
            assertTrue("窗口过小时历史应被预算裁剪", small.history.size < 24)
            val noWindow = h.assembler.build("s", contextWindow = null)
            assertTrue("未声明窗口时只保留最近 12 轮并压缩更早轮次", noWindow.history.size >= 24)
            assertTrue("窗口预算裁剪应比无窗口只按轮数保留更少", small.history.size < noWindow.history.size)
            // 不超过 keepRecent 的短会话在未声明窗口时完整保留
            val shortRows = rows.take(12)
            val shortSession = Harness(snapshot = ChatRequestSnapshot(null, shortRows.asReversed(), emptyList()))
            val fullShort = shortSession.assembler.build("s", contextWindow = null)
            assertEquals(shortRows.size, fullShort.history.size)
            assertTrue(fullShort.history[10].content.startsWith("问题11"))
            // 明确 cue 优先于最后一条用户消息
            h.assembler.build("s", currentText = "当前提问")
            assertEquals("当前提问", h.cueSeen)
            h.assembler.build("s", currentText = "")
            assertEquals("", h.cueSeen)
        }

    @Test
    fun toolResultRowsAndToolImagesFlowIntoHistory() =
        runBlocking {
            val image = ToolImage(byteArrayOf(1, 2), "image/png")
            val snapshot =
                ChatRequestSnapshot(
                    null,
                    listOf(tool(3, "工具输出", callId = "c1"), assistant(2, "答", reasoning = "推理"), user(1, "原问题")),
                    emptyList(),
                )
            val h = Harness(snapshot = snapshot, blocks = listOf("块"))
            val request = h.assembler.build("s", inputImages = listOf(image), currentText = "原问题", toolImages = listOf(image))
            // 动态块追加到最后一条 user 消息尾部；工具图片消息（role=user）在历史中排在最后
            assertEquals(
                listOf("原问题", "答", "工具输出", "以下是工具刚取回的图片，请结合它们回答上面的问题。\n\n块"),
                request.history.map { it.content },
            )
            assertEquals("tool", request.history[2].role)
            assertEquals("c1", request.history[2].toolCallId)
            assertEquals("推理", request.history[1].reasoning)
            assertEquals(listOf(image), request.history.last().images)
            assertEquals(listOf(image), request.inputImages)
            assertEquals("原问题\n\n块", request.inputText)

            val noImages = h.assembler.build("s", inputImages = emptyList(), currentText = "带图文字")
            assertNull("没有图片时 inputText 应为 null，本次提问留在 history", noImages.inputText)
            assertTrue(noImages.history.none { it.images.isNotEmpty() })

            val emptyCurrent = h.assembler.build("s", inputImages = listOf(image), currentText = null)
            assertNull("currentText 为空时 inputText 也应为 null", emptyCurrent.inputText)

            val blankCurrent = h.assembler.build("s", inputImages = listOf(image), currentText = "  ")
            assertEquals("  \n\n块", blankCurrent.inputText)

            val noBlocks = Harness(snapshot = ChatRequestSnapshot(null, listOf(user(1, "q")), emptyList()), blocks = emptyList())
            val plain = noBlocks.assembler.build("s", inputImages = listOf(image), currentText = "q")
            assertEquals("q", plain.inputText)
            assertEquals("无动态块时 history 保持原样", "q", plain.history.single().content)
        }

    @Test
    fun streakWarnsOnlyAtThresholdAndMoodExpires() =
        runBlocking {
            val h = Harness(snapshot = ChatRequestSnapshot(null, listOf(user(1, "q")), emptyList()), blocks = listOf("块"))
            val noStreak = h.assembler.build("s")
            assertEquals("q\n\n块", noStreak.history.single().content)
            assertFalse(noStreak.prompt.contains("连续"))
            assertFalse(
                noStreak.history
                    .single()
                    .content
                    .contains("连续"),
            )

            val below = RepeatStreak()
            repeat(2) { below.observe(AiToolCall(name = "same", arguments = "{}")) }
            assertFalse(
                h.assembler
                    .build("s", streak = below)
                    .history
                    .single()
                    .content
                    .contains("连续"),
            )
            below.observe(AiToolCall(name = "different", arguments = "{}"))
            below.observe(AiToolCall(name = "different", arguments = "{}"))
            below.observe(AiToolCall(name = "different", arguments = "{}"))
            assertTrue(
                h.assembler
                    .build("s", streak = below)
                    .history
                    .single()
                    .content
                    .contains("连续 3 次"),
            )

            val freshMood = MoodState("开心", "轻松", 0.9, System.currentTimeMillis())
            assertTrue(
                h.assembler
                    .build("s", mood = freshMood)
                    .history
                    .single()
                    .content
                    .contains("【推断的语气】开心"),
            )
            val expired = MoodState("开心", "轻松", 0.9, System.currentTimeMillis() - MoodState.TTL_MS - 1)
            assertFalse(
                h.assembler
                    .build("s", mood = expired)
                    .history
                    .single()
                    .content
                    .contains("推断的语气"),
            )
            val future = MoodState("开心", "轻松", 0.9, System.currentTimeMillis() + 60_000)
            assertFalse(
                h.assembler
                    .build("s", mood = future)
                    .history
                    .single()
                    .content
                    .contains("推断的语气"),
            )
        }

    @Test
    fun personaResolvedBySessionIdAndEmptyPersonaLeavesBasePrompt() =
        runBlocking {
            val session = ChatSessionEntity(id = "s", title = "t", createdAt = 1, updatedAt = 1, personaId = "custom")
            val h = Harness(snapshot = ChatRequestSnapshot(session, listOf(user(1, "q")), emptyList()), persona = AiPersona(id = "fallback", prompt = "风格"))
            h.assembler.build("s")
            assertEquals("custom", h.personaIdSeen)
            assertTrue(
                h.assembler
                    .build("s")
                    .prompt
                    .endsWith("## 说话风格与约束\n风格"),
            )
            val noPersona = Harness(snapshot = ChatRequestSnapshot(session.copy(personaId = null), listOf(user(1, "q")), emptyList()), persona = AiPersona.EMPTY)
            noPersona.assembler.build("s")
            assertNull("会话未指定人格时把 null 交给 personaStore 走默认", noPersona.personaIdSeen)
            assertEquals(ChatService.SYSTEM_PROMPT + "\n\n" + ToolEnvelope.instruction(), noPersona.assembler.build("s").prompt)
            val emptySnapshot = Harness(snapshot = ChatRequestSnapshot(null, emptyList(), emptyList()), blocks = listOf("唯一块"))
            val empty = emptySnapshot.assembler.build("s")
            assertEquals("没有任何用户消息时动态块必须单独补一条 user 消息", listOf(AiMessage(AiTurn.ROLE_USER, "唯一块")), empty.history)
            assertNull(emptySnapshot.cueSeen)
        }
}
