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
import com.dhhxfggg.pjm.domain.ai.digest.DigestOutcome
import com.dhhxfggg.pjm.domain.ai.digest.OneShotCompletion
import com.dhhxfggg.pjm.domain.ai.digest.SessionDigest
import com.dhhxfggg.pjm.domain.ai.digest.SessionDigestService
import com.dhhxfggg.pjm.domain.ai.digest.SessionDigestStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 长对话摘要：什么时候做、做完存了什么、下一轮请求里还剩什么。
 *
 * 这里最要紧的是三条**失败模式**，它们都不会报错、只会悄悄变贵或变笨：
 *  - 开关关着却发了请求（用户在为一个没打开的功能付钱）；
 *  - 覆盖进度没推进（每轮都重新摘要同一段）；
 *  - 第二次摘要忘了带上上一版（早期信息被新摘要冲掉）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SessionDigestTest {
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
            ChatSessionEntity(id = sessionId, title = "长会话", createdAt = 1L, updatedAt = 1L),
        )
    }

    /** 写 [rounds] 轮问答；返回最后一条消息的 id */
    private suspend fun seedRounds(rounds: Int): Long {
        var last = 0L
        repeat(rounds) { index ->
            last =
                db.chatDao().insertMessage(
                    ChatMessageEntity(sessionId = sessionId, role = "user", content = "第" + index + "个问题", createdAt = 10L + index),
                )
            last =
                db.chatDao().insertMessage(
                    ChatMessageEntity(sessionId = sessionId, role = "assistant", content = "第" + index + "个回答", createdAt = 20L + index),
                )
        }
        return last
    }

    /** 把「选好了服务与模型」这件事写进配置 */
    private suspend fun configure(enabled: Boolean = true): AiTaskModelSettings {
        val profileId = "p1"
        AiProviderStore(context).saveAll(
            listOf(
                AiProviderProfile(
                    id = profileId,
                    name = "本地测试",
                    presetId = "custom",
                    baseUrl = server.url("/v1").toString().trimEnd('/'),
                    models = emptyList(),
                    currentModelId = "cheap-model",
                ),
            ),
        )
        val settings =
            AiTaskModelSettings(
                digestEnabled = enabled,
                digestProviderId = profileId,
                digestModelId = "cheap-model",
            )
        AiTaskModelStore(context).save(settings)
        return settings
    }

    private fun service(): SessionDigestService {
        val store = SessionDigestStore(context)
        return SessionDigestService(
            chatDao = db.chatDao(),
            store = store,
            taskModels = AiTaskModelStore(context),
            completion = OneShotCompletion(context, AiProviderStore(context)),
        )
    }

    /** 一次成功的补全响应 */
    private fun enqueueAnswer(text: String) {
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "application/json")
                .setBody("{\"choices\":[{\"message\":{\"content\":\"" + text + "\"}}]}"),
        )
    }

    @Test
    fun storeRoundTripsAndRemoves() =
        runBlocking {
            seedSession()
            val store = SessionDigestStore(context)
            store.save(sessionId, SessionDigest("摘要一", coveredThroughId = 42L, coveredTurns = 5, updatedAt = 7L))
            val loaded = store.load(sessionId)
            assertNotNull(loaded)
            assertEquals("摘要一", loaded!!.summary)
            assertEquals(42L, loaded.coveredThroughId)
            assertEquals(5, loaded.coveredTurns)

            store.remove(sessionId)
            assertNull(store.load(sessionId))

            store.save(sessionId, SessionDigest("摘要二", 1L, 1, 1L))
            store.clearAll()
            assertNull(store.load(sessionId))
        }

    @Test
    fun storeKeepsAtMostMaxSessions() =
        runBlocking {
            val store = SessionDigestStore(context)
            repeat(SessionDigestStore.MAX_SESSIONS + 5) { index ->
                store.save("s" + index, SessionDigest("摘要" + index, index.toLong(), 1, index.toLong()))
            }
            val all = store.all.first()
            assertEquals(SessionDigestStore.MAX_SESSIONS, all.size)
            // 淘汰的是最久没更新的那些
            assertNull(all["s0"])
            assertNotNull(all["s" + (SessionDigestStore.MAX_SESSIONS + 4)])
        }

    @Test
    fun disabledByDefaultAndNoRequestIsSent() =
        runBlocking {
            seedSession()
            seedRounds(20)
            // 一次都没配置：开关默认关
            assertEquals(DigestOutcome.SKIPPED_DISABLED, service().maybeDigest(sessionId))
            assertEquals("关着时不该发任何请求", 0, server.requestCount)
        }

    @Test
    fun enabledWithoutAModelAlsoSkips() =
        runBlocking {
            seedSession()
            seedRounds(20)
            // 开关打开但没选模型：仍然什么都不做
            AiTaskModelStore(context).save(AiTaskModelSettings(digestEnabled = true))
            assertEquals(DigestOutcome.SKIPPED_DISABLED, service().maybeDigest(sessionId))
            assertEquals(0, server.requestCount)
        }

    @Test
    fun tooFewRoundsDoNotSpendARequest() =
        runBlocking {
            seedSession()
            configure()
            // 只聊了 2 轮：远不够 12 轮保留 + 3 轮摘要
            seedRounds(2)
            assertEquals(DigestOutcome.SKIPPED_TOO_SHORT, service().maybeDigest(sessionId))
            assertEquals(0, server.requestCount)
        }

    @Test
    fun digestCoversEverythingExceptTheRecentTurns() =
        runBlocking {
            seedSession()
            configure()
            seedRounds(20)
            enqueueAnswer("这是合并后的摘要")

            assertEquals(DigestOutcome.DONE, service().maybeDigest(sessionId))

            val digest = SessionDigestStore(context).load(sessionId)
            assertNotNull(digest)
            assertEquals("这是合并后的摘要", digest!!.summary)
            // 20 轮里留最近 12 轮，被摘要的是前 8 轮
            assertEquals(8, digest.coveredTurns)
            // 覆盖到第 8 轮的最后一条（第 16 条消息）
            assertEquals(16L, digest.coveredThroughId)
        }

    @Test
    fun secondRunFeedsThePreviousSummaryBackIn() =
        runBlocking {
            seedSession()
            configure()
            seedRounds(20)
            enqueueAnswer("第一版摘要")
            assertEquals(DigestOutcome.DONE, service().maybeDigest(sessionId))

            // 再聊 16 轮：留 12 轮、摘要 4 轮，刚好够一次新摘要
            seedRounds(16)
            enqueueAnswer("第二版摘要")
            assertEquals(DigestOutcome.DONE, service().maybeDigest(sessionId))

            // 第二次请求的正文里必须带着上一版摘要 —— 否则「只摘要新增段」会把早期信息冲掉
            val first = server.takeRequest()
            val second = server.takeRequest()
            assertTrue("第一次不该有已有摘要", first.body.readUtf8().contains("还没有摘要"))
            assertTrue("第二次必须带上上一版", second.body.readUtf8().contains("第一版摘要"))
            // 覆盖进度必须前进
            assertTrue(SessionDigestStore(context).load(sessionId)!!.coveredThroughId > 16L)
        }

    @Test
    fun failureLeavesTheOldDigestUntouched() =
        runBlocking {
            seedSession()
            configure()
            seedRounds(20)
            enqueueAnswer("第一版摘要")
            assertEquals(DigestOutcome.DONE, service().maybeDigest(sessionId))
            val before = SessionDigestStore(context).load(sessionId)!!

            seedRounds(16)
            server.enqueue(MockResponse().setResponseCode(500))
            assertEquals(DigestOutcome.FAILED, service().maybeDigest(sessionId))

            val after = SessionDigestStore(context).load(sessionId)!!
            assertEquals("失败不能动旧摘要", before, after)
        }

    @Test
    fun transcriptSkipsToolRowsAndClipsLongMessages() =
        runBlocking {
            seedSession()
            configure()
            // 前 12 轮 + 一条超长助手消息与一条工具回执 + 后 13 轮 = 25 轮。
            // 摘要前 13 轮，超长那条正好落在被摘要的范围里。
            seedRounds(12)
            db.chatDao().insertMessage(
                ChatMessageEntity(sessionId = sessionId, role = "assistant", content = "长".repeat(5000), createdAt = 900L),
            )
            db.chatDao().insertMessage(
                ChatMessageEntity(sessionId = sessionId, role = "tool", content = "工具回执不该进摘要", createdAt = 901L, toolName = "list_cabinet"),
            )
            seedRounds(13)
            enqueueAnswer("摘要")
            assertEquals(DigestOutcome.DONE, service().maybeDigest(sessionId))

            val request = server.takeRequest()
            val body = request.body.readUtf8()
            assertTrue("工具输出不该进摘要（它会被当成用户的话回喂）", !body.contains("工具回执不该进摘要"))
            assertTrue("超长消息要被截断，否则一段话就吃光输入", !body.contains("长".repeat(SessionDigestService.MAX_ROW_CHARS + 10)))
            assertTrue("凭据为空时不该发 Authorization 头", request.getHeader("Authorization") == null)
        }
}
