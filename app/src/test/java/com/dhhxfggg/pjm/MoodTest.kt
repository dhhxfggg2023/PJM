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
import com.dhhxfggg.pjm.domain.ai.mood.MoodAnalyzer
import com.dhhxfggg.pjm.domain.ai.mood.MoodParser
import com.dhhxfggg.pjm.domain.ai.mood.MoodPrompt
import com.dhhxfggg.pjm.domain.ai.mood.MoodState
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
 * 自动心情判断：什么时候发请求、判断出什么、以及**判断不出来时不硬凑**。
 *
 * 这里没有一条测试在验「用户真的难过」—— 那是模型的事，而且可能判断错。
 * 应用要保证的是：只把用户的话送进去、低置信度不采用、结果有有效期、
 * 关着时一次请求都不发。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MoodTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private lateinit var db: AppDatabase
    private lateinit var server: MockWebServer
    private val sessionId = "s1"
    private val now = 1_700_000_000_000L

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        server = MockWebServer()
        server.start()
        runBlocking {
            db.chatDao().insertSession(
                ChatSessionEntity(id = sessionId, title = "心情", createdAt = 1L, updatedAt = 1L),
            )
        }
    }

    @After
    fun tearDown() {
        db.close()
        runCatching { server.shutdown() }
    }

    private suspend fun configure(enabled: Boolean = true) {
        AiProviderStore(context).saveAll(
            listOf(
                AiProviderProfile(
                    id = "p1",
                    name = "测试",
                    presetId = "custom",
                    baseUrl = server.url("/v1").toString().trimEnd('/'),
                    models = emptyList(),
                    currentModelId = "mood-model",
                ),
            ),
        )
        AiTaskModelStore(context).save(
            AiTaskModelSettings(
                moodEnabled = enabled,
                moodProviderId = "p1",
                moodModelId = "mood-model",
            ),
        )
    }

    private fun analyzer(): MoodAnalyzer =
        MoodAnalyzer(
            chatDao = db.chatDao(),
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
    fun parserAcceptsWellFormedOutput() {
        val parsed =
            MoodParser.parse(
                "MOOD: 疲惫\nTONE: 安慰\nCONFIDENCE: 0.8",
                now,
            )
        assertNotNull(parsed)
        assertEquals("疲惫", parsed!!.label)
        assertEquals("安慰", parsed.tone)
        assertEquals(0.8, parsed.confidence, 0.001)
        assertTrue(parsed.isFresh(now + 1000))
    }

    @Test
    fun parserRejectsNoneLowConfidenceAndJunk() {
        assertNull(MoodParser.parse("NONE", now))
        assertNull("置信度太低不该采用", MoodParser.parse("MOOD: 疲惫\nCONFIDENCE: 0.3", now))
        assertNull("标签里混进整句解释时不能注入", MoodParser.parse("MOOD: 用户看起来很疲惫，建议安慰\nCONFIDENCE: 0.9", now))
        assertNull(MoodParser.parse("MOOD: 疲惫", now))
        val fallbackTone = MoodParser.parse("MOOD: 平静\nCONFIDENCE: 0.7", now)
        assertEquals("中性", fallbackTone!!.tone)
    }

    @Test
    fun promptSaysItIsAnInferenceAndExpires() {
        val state = MoodState("疲惫", "安慰", 0.8, now)
        val block = MoodPrompt.render(state, now)!!
        assertTrue("必须写明是推断", block.contains("推断"))
        assertTrue("必须允许判断错", block.contains("可能不准"))
        assertTrue(block.contains("疲惫"))
        assertTrue(block.contains("安慰"))
        assertNull("过期判断不能再影响语气", MoodPrompt.render(state, now + MoodState.TTL_MS + 1))
    }

    @Test
    fun disabledByDefaultSendsNoRequest() =
        runBlocking {
            val mood = analyzer().analyze(sessionId, "今天有点累", now)
            assertNull(mood)
            assertEquals("关着时不该发请求", 0, server.requestCount)
        }

    @Test
    fun enabledWithoutAModelAlsoSkips() =
        runBlocking {
            AiTaskModelStore(context).save(AiTaskModelSettings(moodEnabled = true))
            assertNull(analyzer().analyze(sessionId, "今天有点累", now))
            assertEquals(0, server.requestCount)
        }

    @Test
    fun shortMessageIsSkipped() =
        runBlocking {
            configure()
            assertNull(analyzer().analyze(sessionId, "嗯", now))
            assertEquals(0, server.requestCount)
        }

    @Test
    fun analyzeReturnsDetectedMood() =
        runBlocking {
            configure()
            enqueueAnswer("MOOD: 疲惫\nTONE: 安慰\nCONFIDENCE: 0.8")
            val mood = analyzer().analyze(sessionId, "今天真的有点撑不住了", now)
            assertNotNull(mood)
            assertEquals("疲惫", mood!!.label)
            assertEquals("安慰", mood.tone)
            assertEquals(0.8, mood.confidence, 0.001)
        }

    @Test
    fun failureReturnsNullAndDoesNotThrow() =
        runBlocking {
            configure()
            server.enqueue(MockResponse().setResponseCode(500))
            assertNull(analyzer().analyze(sessionId, "今天有点累", now))
        }

    @Test
    fun promptOnlySendsUserMessages() =
        runBlocking {
            configure()
            db.chatDao().insertMessage(
                ChatMessageEntity(sessionId = sessionId, role = "assistant", content = "助手的回答不该进心情判断", createdAt = 2L),
            )
            db.chatDao().insertMessage(
                ChatMessageEntity(sessionId = sessionId, role = "user", content = "最近工作堆积得很多", createdAt = 3L),
            )
            enqueueAnswer("NONE")
            assertNull(analyzer().analyze(sessionId, "有点喘不过气", now))

            val body = server.takeRequest().body.readUtf8()
            assertTrue(body.contains("最近工作堆积得很多"))
            assertTrue("助手的话不能作为判断用户心情的依据", !body.contains("助手的回答不该进心情判断"))
        }
}
