package com.dhhxfggg.pjm

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.data.db.AppDatabase
import com.dhhxfggg.pjm.data.model.ChatMessageEntity
import com.dhhxfggg.pjm.data.model.ChatSessionEntity
import com.dhhxfggg.pjm.domain.ai.AiProviderProfile
import com.dhhxfggg.pjm.domain.ai.AiProviderStore
import com.dhhxfggg.pjm.domain.ai.digest.AiTaskModelSettings
import com.dhhxfggg.pjm.domain.ai.digest.AiTaskModelStore
import com.dhhxfggg.pjm.domain.ai.digest.OneShotCompletion
import com.dhhxfggg.pjm.domain.ai.memory.AiMemorySettings
import com.dhhxfggg.pjm.domain.ai.memory.ConsolidateOutcome
import com.dhhxfggg.pjm.domain.ai.memory.MemoryCandidate
import com.dhhxfggg.pjm.domain.ai.memory.MemoryCandidateDraft
import com.dhhxfggg.pjm.domain.ai.memory.MemoryCandidateParser
import com.dhhxfggg.pjm.domain.ai.memory.MemoryCandidateStore
import com.dhhxfggg.pjm.domain.ai.memory.MemoryConsolidator
import com.dhhxfggg.pjm.domain.ai.memory.MemoryStore
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 记忆整理：什么时候花钱、提取了什么、什么时候**不**写进记忆库。
 *
 * 最要紧的三条：
 *  - 关着的时候一次请求都不能发；
 *  - 只喂用户说的话，助手的话不能变成「用户的事实」；
 *  - 候选只进待确认队列，绝不自动写库。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MemoryConsolidationTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private lateinit var db: AppDatabase
    private lateinit var server: MockWebServer

    private val sessionId = "s1"

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        db.close()
        runCatching { server.shutdown() }
    }

    private suspend fun seedSession() {
        db.chatDao().insertSession(
            ChatSessionEntity(id = sessionId, title = "记忆整理", createdAt = 1L, updatedAt = 1L),
        )
    }

    /** 写 [rounds] 轮问答；返回最后一条消息的 id */
    private suspend fun seedRounds(rounds: Int): Long {
        var last = 0L
        repeat(rounds) { index ->
            last =
                db.chatDao().insertMessage(
                    ChatMessageEntity(sessionId = sessionId, role = "user", content = "第" + index + "个问题：我在做 PJM", createdAt = 10L + index),
                )
            last =
                db.chatDao().insertMessage(
                    ChatMessageEntity(sessionId = sessionId, role = "assistant", content = "助手的回答不该进整理", createdAt = 20L + index),
                )
        }
        return last
    }

    private suspend fun configure(enabled: Boolean = true) {
        AiProviderStore(context).saveAll(
            listOf(
                AiProviderProfile(
                    id = "p1",
                    name = "本地测试",
                    presetId = "custom",
                    baseUrl = server.url("/v1").toString().trimEnd('/'),
                    models = emptyList(),
                    currentModelId = "cheap-model",
                ),
            ),
        )
        AiTaskModelStore(context).save(
            AiTaskModelSettings(
                consolidateEnabled = enabled,
                consolidateProviderId = "p1",
                consolidateModelId = "cheap-model",
            ),
        )
        MemoryStore(context).saveSettings(AiMemorySettings(masterEnabled = true))
    }

    private fun service(): MemoryConsolidator =
        MemoryConsolidator(
            chatDao = db.chatDao(),
            memoryStore = MemoryStore(context),
            candidates = MemoryCandidateStore(context),
            taskModels = AiTaskModelStore(context),
            completion = OneShotCompletion(context, AiProviderStore(context)),
        )

    private fun enqueueAnswer(text: String) {
        val escaped =
            text
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "application/json")
                .setBody("{\"choices\":[{\"message\":{\"content\":\"" + escaped + "\"}}]}"),
        )
    }

    @Test
    fun disabledByDefaultSendsNoRequest() =
        runBlocking {
            seedSession()
            seedRounds(10)
            assertEquals(ConsolidateOutcome.SKIPPED_DISABLED, service().maybeExtract(sessionId))
            assertEquals("关着时不该发任何请求", 0, server.requestCount)
        }

    @Test
    fun enabledWithoutAModelAlsoSkips() =
        runBlocking {
            seedSession()
            seedRounds(10)
            AiTaskModelStore(context).save(AiTaskModelSettings(consolidateEnabled = true))
            MemoryStore(context).saveSettings(AiMemorySettings(masterEnabled = true))
            assertEquals(ConsolidateOutcome.SKIPPED_DISABLED, service().maybeExtract(sessionId))
            assertEquals(0, server.requestCount)
        }

    @Test
    fun memoryMasterSwitchOffMeansNoCollectionAtAll() =
        runBlocking {
            seedSession()
            seedRounds(10)
            configure()
            // 整理开着，但长期记忆总开关关着
            MemoryStore(context).saveSettings(AiMemorySettings(masterEnabled = false))
            assertEquals(ConsolidateOutcome.SKIPPED_DISABLED, service().maybeExtract(sessionId))
            assertEquals("关掉记忆之后不该偷偷攒候选", 0, server.requestCount)
        }

    @Test
    fun tooFewUserMessagesDoNotSpendARequest() =
        runBlocking {
            seedSession()
            configure()
            seedRounds(2)
            assertEquals(ConsolidateOutcome.SKIPPED_TOO_SHORT, service().maybeExtract(sessionId))
            assertEquals(0, server.requestCount)
        }

    @Test
    fun extractionEnqueuesCandidatesAndOnlyFeedsUserWords() =
        runBlocking {
            seedSession()
            configure()
            val lastId = seedRounds(3)
            enqueueAnswer("FACT: 用户在做一款叫 PJM 的应用\nNOTE: 用户最近在密集修 Android 项目")

            assertEquals(ConsolidateOutcome.DONE, service().maybeExtract(sessionId))

            val pending = MemoryCandidateStore(context).load().pending
            assertEquals(2, pending.size)
            assertEquals("用户在做一款叫 PJM 的应用", pending[0].text)
            assertEquals(MemoryCandidate.Kind.FACT, pending[0].kind)
            assertEquals("用户最近在密集修 Android 项目", pending[1].text)
            assertEquals(MemoryCandidate.Kind.REFLECTION, pending[1].kind)
            // 进度必须前进，否则同一段对话下一轮会再整理一遍
            assertEquals(lastId, MemoryCandidateStore(context).cursor(sessionId))

            val body = server.takeRequest().body.readUtf8()
            assertTrue("用户的话要进请求", body.contains("我在做 PJM"))
            assertTrue("助手的话不能进请求（否则会变成用户的事实）", !body.contains("助手的回答不该进整理"))
        }

    @Test
    fun candidateIsNotWrittenIntoMemoryUntilApproved() =
        runBlocking {
            seedSession()
            configure()
            seedRounds(3)
            enqueueAnswer("FACT: 用户在做一款叫 PJM 的应用")
            assertEquals(ConsolidateOutcome.DONE, service().maybeExtract(sessionId))

            // 关键断言：整理完成不等于记忆库里有东西
            assertEquals(0, MemoryStore(context).load().entries.size)
            assertEquals(1, MemoryCandidateStore(context).load().pending.size)
        }

    @Test
    fun duplicateOfExistingMemoryIsNotEnqueued() =
        runBlocking {
            seedSession()
            configure()
            MemoryStore(context).addEntry("用户在做 PJM")
            seedRounds(3)
            enqueueAnswer("FACT: 用户在做 PJM")

            assertEquals(ConsolidateOutcome.DONE, service().maybeExtract(sessionId))
            assertEquals(0, MemoryCandidateStore(context).load().pending.size)
        }

    @Test
    fun rejectedSentenceIsNotProposedAgain() =
        runBlocking {
            seedSession()
            configure()
            seedRounds(3)
            enqueueAnswer("FACT: 用户在做一款叫 PJM 的应用")
            assertEquals(ConsolidateOutcome.DONE, service().maybeExtract(sessionId))
            val store = MemoryCandidateStore(context)
            val candidateId =
                store
                    .load()
                    .pending
                    .single()
                    .id
            store.reject(candidateId)
            assertEquals(0, store.load().pending.size)

            seedRounds(3)
            enqueueAnswer("FACT: 用户在做一款叫 PJM 的应用")
            assertEquals(ConsolidateOutcome.DONE, service().maybeExtract(sessionId))
            assertEquals("用户已经忽略过的句子不该再提", 0, store.load().pending.size)
        }

    @Test
    fun failureLeavesTheCursorUntouched() =
        runBlocking {
            seedSession()
            configure()
            seedRounds(3)
            server.enqueue(MockResponse().setResponseCode(500))

            assertEquals(ConsolidateOutcome.FAILED, service().maybeExtract(sessionId))
            assertEquals("失败不能推进进度，否则这段对话永远不会再被整理", 0L, MemoryCandidateStore(context).cursor(sessionId))
            assertEquals(0, MemoryCandidateStore(context).load().pending.size)
        }

    @Test
    fun queueFullSkipsTheRequest() =
        runBlocking {
            seedSession()
            configure()
            seedRounds(3)
            val store = MemoryCandidateStore(context)
            store.enqueue(
                sessionId,
                (1..MemoryCandidateStore.MAX_PENDING).map {
                    MemoryCandidateDraft("这是一条待确认的记忆 " + it, MemoryCandidate.Kind.FACT)
                },
            )
            assertEquals(ConsolidateOutcome.SKIPPED_QUEUE_FULL, service().maybeExtract(sessionId))
            assertEquals("队列满了还发请求，等于继续堆", 0, server.requestCount)
        }

    @Test
    fun promptCarriesExistingMemorySoTheModelDoesNotRepeatIt() =
        runBlocking {
            seedSession()
            configure()
            MemoryStore(context).addEntry("用户喜欢喝拿铁")
            seedRounds(3)
            enqueueAnswer("NONE")

            assertEquals(ConsolidateOutcome.DONE, service().maybeExtract(sessionId))
            val body = server.takeRequest().body.readUtf8()
            assertTrue(body.contains("已有记忆"))
            assertTrue(body.contains("用户喜欢喝拿铁"))
        }

    @Test
    fun addUniqueSkipsTheSameSentenceButManualAddStillAllowsIt() =
        runBlocking {
            val store = MemoryStore(context)
            store.addUnique("用户在做 PJM")
            assertNull("同一句话（空白不同）不该再加一次", store.addUnique(" 用户在做  PJM "))
            assertEquals(1, store.load().entries.size)

            // 手动添加保持原行为：用户明确要加两遍是他的自由
            store.addEntry("用户在做 PJM")
            assertEquals(2, store.load().entries.size)
        }

    @Test
    fun parserAcceptsPrefixesFencesAndPlainLines() {
        val prefixed =
            MemoryCandidateParser.parse(
                "```\nFACT: 用户在做一款叫 PJM 的应用\nNOTE: 用户最近在密集修 Android 项目\n```",
            )
        assertEquals(2, prefixed.size)
        assertEquals(MemoryCandidate.Kind.REFLECTION, prefixed[1].kind)

        val plain = MemoryCandidateParser.parse("用户喜欢喝拿铁，不加糖")
        assertEquals(1, plain.size)
        assertEquals(MemoryCandidate.Kind.FACT, plain.single().kind)

        assertEquals(0, MemoryCandidateParser.parse("NONE").size)
        assertEquals("太短的句子不是记忆", 0, MemoryCandidateParser.parse("FACT: 好的").size)
    }

    @Test
    fun parserCapsAtThreeAndDropsHeadings() {
        val raw =
            "以下是提取结果：\n" +
                "1. FACT: 第一条稳定事实\n" +
                "2. FACT: 第二条稳定事实\n" +
                "3. FACT: 第三条稳定事实\n" +
                "4. FACT: 第四条稳定事实"
        val parsed = MemoryCandidateParser.parse(raw)
        assertEquals(MemoryCandidateParser.MAX_CANDIDATES, parsed.size)
        assertTrue(parsed.none { it.text.endsWith("：") })
    }
}
