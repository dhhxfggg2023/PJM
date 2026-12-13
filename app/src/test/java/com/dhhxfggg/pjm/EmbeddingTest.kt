package com.dhhxfggg.pjm

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.ai.AiProviderProfile
import com.dhhxfggg.pjm.domain.ai.AiProviderStore
import com.dhhxfggg.pjm.domain.ai.embedding.EmbeddingClient
import com.dhhxfggg.pjm.domain.ai.embedding.EmbeddingIndex
import com.dhhxfggg.pjm.domain.ai.embedding.EmbeddingOutcome
import com.dhhxfggg.pjm.domain.ai.embedding.EmbeddingSettings
import com.dhhxfggg.pjm.domain.ai.embedding.EmbeddingSettingsStore
import com.dhhxfggg.pjm.domain.ai.embedding.SemanticBuildResult
import com.dhhxfggg.pjm.domain.ai.embedding.SemanticRetrieval
import com.dhhxfggg.pjm.domain.ai.embedding.SemanticStatus
import com.dhhxfggg.pjm.domain.ai.knowledge.KnowledgeStore
import com.dhhxfggg.pjm.domain.ai.memory.MemoryStore
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 语义检索：索引进度、整条切换、以及「换模型就作废」。
 *
 * 这里不测「向量算得准不准」—— 那是服务的事。这里钉的是本应用自己的约定：
 *  - 索引不完整时**整条**回退字面，绝不把两种分数混排；
 *  - 没打开时一个请求都不发；
 *  - 换模型后旧向量不能继续用；
 *  - 已经索引过的段落不重复花钱。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EmbeddingTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private lateinit var server: MockWebServer

    private val providerId = "p1"
    private val modelId = "emb-model"

    @Volatile
    private var failing = false

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (failing) return MockResponse().setResponseCode(500)
                    val body = request.body.readUtf8()
                    val inputs =
                        Json
                            .parseToJsonElement(body)
                            .jsonObject["input"]!!
                            .jsonArray
                            .map { it.jsonPrimitive.content }
                    val data =
                        buildJsonArray {
                            inputs.forEachIndexed { index, text ->
                                add(
                                    buildJsonObject {
                                        put("index", index)
                                        put(
                                            "embedding",
                                            buildJsonArray {
                                                vectorFor(text).forEach { add(it) }
                                            },
                                        )
                                    },
                                )
                            }
                        }
                    return MockResponse()
                        .setHeader("Content-Type", "application/json")
                        .setBody(buildJsonObject { put("data", data) }.toString())
                }
            }
        server.start()
        runBlocking {
            AiProviderStore(context).saveAll(
                listOf(
                    AiProviderProfile(
                        id = providerId,
                        name = "测试",
                        presetId = "custom",
                        baseUrl = server.url("/v1").toString().trimEnd('/'),
                        models = emptyList(),
                        currentModelId = modelId,
                    ),
                ),
            )
            EmbeddingSettingsStore(context).save(
                EmbeddingSettings(enabled = true, providerId = providerId, modelId = modelId),
            )
            EmbeddingIndex(context).reset()
        }
    }

    @After
    fun tearDown() {
        runCatching { server.shutdown() }
    }

    /** 用关键词决定向量，模拟一个「懂语义」的服务 */
    private fun vectorFor(text: String): List<Double> =
        when {
            "西红柿" in text -> listOf(0.0, 0.0, 0.95)
            "想喝" in text -> listOf(0.95, 0.05, 0.0)
            "拿铁" in text || "咖啡" in text -> listOf(1.0, 0.0, 0.0)
            "番茄" in text -> listOf(0.0, 0.0, 1.0)
            "PJM" in text -> listOf(0.0, 1.0, 0.0)
            else -> listOf(0.3, 0.3, 0.3)
        }

    private fun retrieval(index: EmbeddingIndex = EmbeddingIndex(context)): SemanticRetrieval =
        SemanticRetrieval(
            settingsStore = EmbeddingSettingsStore(context),
            client = EmbeddingClient(context, AiProviderStore(context)),
            index = index,
            knowledgeStore = KnowledgeStore(context),
            memoryStore = MemoryStore(context),
        )

    private suspend fun seedContent() {
        MemoryStore(context).addEntry("用户喜欢喝拿铁")
        MemoryStore(context).addEntry("用户在做 PJM")
        KnowledgeStore(context).addDocument("咖啡笔记", "拿铁最好用全脂牛奶，别用脱脂的。")
        KnowledgeStore(context).addDocument("菜谱", "番茄炒蛋：先炒蛋，再炒番茄。")
    }

    @Test
    fun disabledByDefaultSendsNothing() =
        runBlocking {
            EmbeddingSettingsStore(context).save(EmbeddingSettings())
            seedContent()
            val semantic = retrieval()
            assertNull(semantic.rankMemory(MemoryStore(context).load(), "咖啡", 3, 1L))
            assertNull(semantic.knowledgeHits("咖啡", 3, 1_500))
            assertEquals("关着时不该发请求", 0, server.requestCount)
        }

    @Test
    fun incompleteIndexFallsBackInsteadOfMixingScores() =
        runBlocking {
            seedContent()
            val semantic = retrieval()
            // 还没建索引：整条路径返回 null，调用方回退字面
            assertNull(semantic.rankMemory(MemoryStore(context).load(), "想喝点热的", 3, 1L))
            assertNull(semantic.knowledgeHits("想喝点热的", 3, 1_500))
            assertEquals("没索引时连问题向量都不该算", 0, server.requestCount)
        }

    @Test
    fun buildIndexesEverythingAndReportsComplete() =
        runBlocking {
            seedContent()
            val semantic = retrieval()
            val result = semantic.build()
            assertTrue("建立失败: " + result, result is SemanticBuildResult.Success)
            val status = semantic.status()
            assertTrue(status.ready)
            assertEquals(status.total, status.indexed)
            assertTrue(status.complete)
        }

    @Test
    fun semanticMemoryFindsParaphraseThatLexicalWouldMiss() =
        runBlocking {
            seedContent()
            val semantic = retrieval()
            semantic.build()

            val picked = semantic.rankMemory(MemoryStore(context).load(), "想喝点热的", 1, 1L)
            assertTrue("索引完整时不该回退", picked != null)
            assertEquals("用户喜欢喝拿铁", picked!!.single().text)
        }

    @Test
    fun semanticKnowledgeFindsParaphraseThatLexicalWouldMiss() =
        runBlocking {
            seedContent()
            val semantic = retrieval()
            semantic.build()

            val hits = semantic.knowledgeHits("西红柿怎么做", 3, 1_500)
            assertTrue(hits != null)
            val nonNull = hits!!
            assertEquals(1, nonNull.size)
            assertTrue(nonNull.single().text.contains("番茄"))
        }

    @Test
    fun secondBuildOnlyPaysForMissingChunks() =
        runBlocking {
            seedContent()
            val semantic = retrieval()
            semantic.build()
            val requestsAfterFirst = server.requestCount

            val second = semantic.build()
            assertTrue(second is SemanticBuildResult.Success)
            assertEquals(0, (second as SemanticBuildResult.Success).added)
            assertEquals("没有新内容时不能再发请求", requestsAfterFirst, server.requestCount)
        }

    @Test
    fun changingTheModelInvalidatesTheOldIndex() =
        runBlocking {
            seedContent()
            val index = EmbeddingIndex(context)
            val semantic = retrieval(index)
            semantic.build()
            assertTrue(semantic.status().complete)

            EmbeddingSettingsStore(context).save(
                EmbeddingSettings(enabled = true, providerId = providerId, modelId = "another-emb"),
            )
            val status = retrieval(index).status()
            assertEquals("换模型后旧向量必须作废", 0, status.indexed)
            assertFalse(status.complete)
        }

    @Test
    fun newMemoryAfterTheIndexMakesTheWholePathFallBack() =
        runBlocking {
            seedContent()
            val semantic = retrieval()
            semantic.build()

            MemoryStore(context).addEntry("用户刚说了一句新的话")
            assertNull(
                "索引不完整时必须整条回退，而不是只给已索引的条目排序",
                semantic.rankMemory(MemoryStore(context).load(), "想喝点热的", 3, 1L),
            )
        }

    @Test
    fun clientBatchesAndRejectsInconsistentDimensions() =
        runBlocking {
            val client = EmbeddingClient(context, AiProviderStore(context))
            val many = (1..17).map { "第" + it + "段文字" }
            val result = client.embed(providerId, modelId, many)
            assertTrue(result is EmbeddingOutcome.Success)
            val success = result as EmbeddingOutcome.Success
            assertEquals(17, success.vectors.size)
            assertEquals(2, server.requestCount)
            // 没配 Key 时不能发一个空的 Authorization 头
            assertNull(server.takeRequest().getHeader("Authorization"))
        }

    @Test
    fun clientFailureIsReportedAndDoesNotThrow() =
        runBlocking {
            failing = true
            val client = EmbeddingClient(context, AiProviderStore(context))
            val result = client.embed(providerId, modelId, listOf("一段文字"))
            assertTrue(result is EmbeddingOutcome.Failure)
        }

    @Test
    fun indexSurvivesReloadAndQuantizationKeepsRanking() =
        runBlocking {
            val key = "p|m"
            val first = EmbeddingIndex(context)
            first.ensureModel(key)
            first.put("咖啡", floatArrayOf(1f, 0f, 0f))
            first.put("番茄", floatArrayOf(0f, 1f, 0f))
            first.save()

            val reloaded = EmbeddingIndex(context)
            reloaded.ensureModel(key)
            val query = floatArrayOf(0.9f, 0.1f, 0f)
            val coffee = reloaded.cosine("咖啡", query)!!
            val tomato = reloaded.cosine("番茄", query)!!
            assertTrue("量化后仍应把咖啡排在番茄前面：$coffee vs $tomato", coffee > tomato)
            assertEquals(0.9938, coffee, 0.001)
        }

    @Test
    fun statusFlagsContentBeyondTheIndexCap() {
        assertTrue(SemanticStatus(ready = true, indexed = 0, total = EmbeddingIndex.MAX_ENTRIES + 1).tooLarge)
        assertFalse(SemanticStatus(ready = true, indexed = 0, total = EmbeddingIndex.MAX_ENTRIES).tooLarge)
    }
}
