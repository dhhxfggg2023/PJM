package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.AiModelCatalog
import com.dhhxfggg.pjm.domain.ai.AiReasoningEffort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 模型列表解析的契约测试。
 *
 * ### 为什么这组断言必须有
 *
 * 「自动识别模型」是这一版的核心功能 —— 但它**不能**把页面搞挂。
 * 服务端返回的形状不止一种（OpenAI 标准只有 `id`、网关还会给
 * `name` 与 `reasoning.openai_efforts`、自建网关给 `models` 数组），
 * 还可能返回乱七八糟的东西（错误页、空数组、HTML）。
 *
 * 这些情况下都必须**降级**，而不是抛异常 ——
 * 抛了的话，用户新建一个服务后整页就打不开了。
 */
class AiModelCatalogTest {
    private val catalog = AiModelCatalog()

    @Test
    fun parse_openAiStandardShape() {
        val body =
            """
            {"object":"list","data":[
              {"id":"deepseek-flash","object":"model","owned_by":"deepseek"},
              {"id":"deepseek-v4-pro","object":"model","owned_by":"deepseek"}
            ]}
            """.trimIndent()
        assertEquals(listOf("deepseek-flash", "deepseek-v4-pro"), catalog.parseModels(body).map { it.id })
    }

    @Test
    fun parse_gatewayShapeWithModelsArray() {
        // 一些自建网关返回 {"models": ["a", "b"]} 而不是标准形状
        val body = """{"models":["qwen3","llama3"]}"""
        assertEquals(listOf("qwen3", "llama3"), catalog.parseModels(body).map { it.id })
    }

    @Test
    fun parse_readsDisplayNameAndSupportedEfforts() {
        // 网关的富元数据：给好看的名字，并声明这个模型实际支持哪些档位。
        // 这两个信息如果不解析，界面上就只能显示
        // 「buddy/deepseek-v4.1-flash」这种带前缀的 id，思考强度也无从选起。
        val body =
            """
            {"data":[{
              "id":"buddy/deepseek-v4.1-flash",
              "name":"DeepSeek-V4.1-Flash · x0.11",
              "reasoning":{"default":"max","openai_efforts":["low","high","max"]}
            }]}
            """.trimIndent()
        val model = catalog.parseModels(body).single()
        assertEquals("buddy/deepseek-v4.1-flash", model.id)
        assertEquals("DeepSeek-V4.1-Flash · x0.11", model.displayName)
        assertEquals(
            listOf(AiReasoningEffort.LOW, AiReasoningEffort.HIGH, AiReasoningEffort.MAX),
            model.supportedEfforts,
        )
        assertEquals(AiReasoningEffort.MAX, model.defaultEffort)
    }

    @Test
    fun parse_effortsOmitUnknownValues() {
        // 网关可能返回 we 不认识的值（新加的档位名）。认不出就丢那一个，
        // 不能让整条模型解析失败。
        val body =
            """{"data":[{"id":"m","reasoning":{"openai_efforts":["low","galaxy-brain","high"]}}]}"""
        assertEquals(
            listOf(AiReasoningEffort.LOW, AiReasoningEffort.HIGH),
            catalog.parseModels(body).single().supportedEfforts,
        )
    }

    @Test
    fun parse_modelWithoutReasoningHasNoEfforts() {
        // OpenAI 官方只回 id —— 没有声明就是空列表，界面据此不显示思考强度入口。
        val body = """{"data":[{"id":"gpt-4o-mini"}]}"""
        val model = catalog.parseModels(body).single()
        assertTrue(model.supportedEfforts.isEmpty())
        assertNull(model.defaultEffort)
        assertNull(model.displayName)
    }

    @Test
    fun parse_readsContextWindow() {
        // 网关会声明 context_window —— 它是「已占用上下文 %」的分母。
        // 不解析的话，输入框下方那行只能显示绝对 token 数，
        // 用户看不出「离上限还有多远」。
        val body = """{"data":[{"id":"m","context_window":1000000}]}"""
        assertEquals(1_000_000, catalog.parseModels(body).single().contextWindow)
    }

    @Test
    fun parse_absentContextWindowIsNull() {
        // OpenAI 官方 /models 不返回 context_window。这里是**不知道**，
        // 不能退化成 0 或某个常见值 —— 那会让占用率显示成一个编造的数字。
        val body = """{"data":[{"id":"gpt-4o-mini"}]}"""
        assertNull(catalog.parseModels(body).single().contextWindow)
    }

    @Test
    fun parse_nonPositiveContextWindowIsNull() {
        // 0 / 负数做分母毫无意义；当成「没声明」处理，而不是显示 0% 的分母。
        val body = """{"data":[{"id":"a","context_window":0},{"id":"b","context_window":-5}]}"""
        val models = catalog.parseModels(body)
        assertNull(models[0].contextWindow)
        assertNull(models[1].contextWindow)
    }

    @Test
    fun parse_skipsEntriesWithoutId() {
        val body = """{"data":[{"id":"good"},{"object":"model"},{"id":""}]}"""
        assertEquals(listOf("good"), catalog.parseModels(body).map { it.id })
    }

    @Test
    fun parse_malformedBodyYieldsEmptyList() {
        // 解析失败必须返回空列表 —— 调用方据此显示「未能识别模型」
        assertTrue(catalog.parseModels("not json").isEmpty())
        assertTrue(catalog.parseModels("<html>502</html>").isEmpty())
        assertTrue(catalog.parseModels("").isEmpty())
        assertTrue(catalog.parseModels("[]").isEmpty())
    }

    @Test
    fun parse_emptyDataYieldsEmptyList() {
        assertTrue(catalog.parseModels("""{"data":[]}""").isEmpty())
    }

    @Test
    fun parse_stringArrayInsideData() {
        // 少数网关把 data 直接写成字符串数组
        assertEquals(listOf("a", "b"), catalog.parseModels("""{"data":["a","b"]}""").map { it.id })
    }

    // ---------------------------------------------------------------------
    // 「空列表」与「解析失败」必须分开
    //
    // 上一版两者都返回空列表，界面只能说「没能识别模型，请检查地址或 Key」。
    // 实测日志里真正原因是 HTTP 401，但提示里把 Key 列成「可能之一」——
    // 用户刚填完 Key，不会想到是它的问题。分开之后提示才是可执行的。
    // ---------------------------------------------------------------------

    @Test
    fun looksLikeModelList_acceptsEmptyDataArray() {
        // 合法但空：服务端确实没有可列出的模型
        assertTrue(catalog.looksLikeModelList("""{"object":"list","data":[]}"""))
    }

    @Test
    fun looksLikeModelList_acceptsEmptyModelsArray() {
        assertTrue(catalog.looksLikeModelList("""{"models":[]}"""))
    }

    @Test
    fun looksLikeModelList_rejectsErrorPage() {
        // 这些都不是模型列表：当成「服务端没模型」会掩盖真正的原因
        assertFalse(catalog.looksLikeModelList("<html>502 Bad Gateway</html>"))
        assertFalse(catalog.looksLikeModelList("""{"error":{"message":"invalid key"}}"""))
        assertFalse(catalog.looksLikeModelList(""))
        assertFalse(catalog.looksLikeModelList("not json"))
    }

    @Test
    fun looksLikeModelList_rejectsNonObjectRoot() {
        // `[]` 这种根是数组的响应不是 OpenAI 兼容形状
        assertFalse(catalog.looksLikeModelList("[]"))
    }
}
