package com.dhhxfggg.pjm.domain.ai.tool

import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.ai.ToolOutputLimit
import com.dhhxfggg.pjm.domain.ai.search.SearchProvider
import com.dhhxfggg.pjm.domain.ai.search.SearchSettingsStore
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.domain.util.callAwait
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 联网搜索工具。
 *
 * 动作类别是 [AiActionClass.SEARCH] —— 它主动访问外部网络。发出去的是模型自己拟的
 * 检索词，不是用户的文件，所以没有并进 [AiActionClass.SEND_OUT]；
 * 但检索词由上下文推出来、理论上可能带上刚才聊的内容，所以仍按「需批准」处理，
 * 用户点过「始终允许」之后才免打扰。
 *
 * ### 为什么「搜索」和「读网页」是两个工具
 * 搜索结果只给标题、链接与摘要，模型**没法凭空知道正文**；用户说「总结这个链接」时，
 * 它需要另一条按 URL 取正文的能力（见 [ReadWebPageTool]）。
 * 两者同属 [AiActionClass.SEARCH]，一次策略就能同时约束住这一对能力。
 *
 * ### 为什么未配置时直接报错
 * 没开启、没选服务或没填 Key 时**绝不编造任何结果** —— 若这里返回一段看似合理的
 * 内容，用户会以为真的搜到了。报错并把「去哪开」说清楚，才是用户能自己修好的失败。
 *
 * ### 端点与参数以服务方官方文档为准
 * 搜索端点是 `POST https://api.deepseek.com/v1/tools/search`，参数用 `count`
 * （不是 `max_results`），返回 `results` 数组，字段为 `title` / `url` / `snippet` /
 * `summary` / `content`。解析**按宽容原则**做：取不到的字段填空串，
 * 不让整次调用失败。
 */
@Singleton
class WebSearchTool
    @Inject
    constructor(
        private val settingsStore: SearchSettingsStore,
    ) : AiTool {
        // 两个超时各管一段：connectTimeout 管「连不上」，callTimeout 管「连上了但很久
        // 都没完整结束」。整体上限比只卡读超时更符合用户预期 —— 连接、写请求、读响应
        // 共用这 20 秒；超时后这次 call 会被自动取消，与 callAwait 的取消是同一套语义。
        // 别把 readTimeout 加回来当兜底：两者同时存在时，整体时长会变得不可预期。
        private val client =
            OkHttpClient
                .Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .callTimeout(20, TimeUnit.SECONDS)
                .build()

        override val name: String = "web_search"

        override val description: String =
            "联网搜索网页，返回若干条结果的标题、链接与摘要。" +
                "要读某条结果的正文，再用 read_web_page 打开它给出的链接。"

        override val actionClass: AiActionClass = AiActionClass.SEARCH

        override val parameters: String =
            ToolParameters.objectSchema(
                mapOf(
                    "query" to prop(ToolParameters.Type.STRING, "检索词"),
                    "max_results" to prop(ToolParameters.Type.INTEGER, "最多返回多少条结果，默认 5，范围 1-10"),
                ),
                required = listOf("query"),
            )

        /**
         * 检索词会**离开本机**。
         *
         * 模型可以把用户文件里的内容拼进检索词 ——
         * 那样文件内容就到了搜索服务方。闸门据此在执行前检查载荷。
         */
        override fun outboundPayload(args: Map<String, JsonElement>): String? {
            val query = args["query"]?.let { (it as? JsonPrimitive)?.content }
            return query
        }

        override suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope {
            val query =
                args["query"]
                    ?.let { (it as? JsonPrimitive)?.content }
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?: return ToolEnvelope.Error(toolName = name, message = "缺少 query（检索词）")
            val maxResults =
                args["max_results"]
                    ?.let { (it as? JsonPrimitive)?.content?.toIntOrNull() }
                    ?.coerceIn(MIN_RESULTS, MAX_RESULTS)
                    ?: DEFAULT_RESULTS

            // 请求在 callAwait 里挂起，但拿到响应后读响应体仍是阻塞读，所以整段留在 IO 线程。
            // 提前返回统一放在下面的私有函数里 —— 在协程块内提前 return
            // 会让 withContext 的返回类型推断成 Unit，编译器报类型不匹配。
            return withContext(Dispatchers.IO) {
                runCatching { search(query, maxResults) }
                    .getOrElse { e ->
                        // 取消不是失败：原样抛出，协程才会被标记为已取消，
                        // 用户也不会收到一条假的「搜索失败」。
                        if (e is CancellationException) throw e
                        PjmLogger.w(TAG, "联网搜索失败", e)
                        ToolEnvelope.Error(
                            toolName = name,
                            message = "联网搜索失败：" + (e.message ?: e.javaClass.simpleName),
                        )
                    }
            }
        }

        /**
         * 读配置、按服务分发、组装载荷。
         *
         * 单独抽出来是为了能**提前返回**：普通函数的 `return` 不牵扯协程块的类型推断。
         */
        private suspend fun search(
            query: String,
            maxResults: Int,
        ): ToolEnvelope {
            val settings = settingsStore.load()
            // 配置不全时不去请求，也不返回看似空的「结果」：那会被误读成「网上没有」
            if (!settings.isUsable) return notConfigured()
            val provider = settings.provider ?: return notConfigured()
            val apiKey = settings.apiKey.orEmpty()

            val outcome =
                when (provider) {
                    SearchProvider.DEEPSEEK -> searchDeepSeek(apiKey, query, maxResults)
                    SearchProvider.TAVILY -> searchTavily(apiKey, query, maxResults)
                }

            return when (outcome) {
                is SearchOutcome.Failure -> ToolEnvelope.Error(toolName = name, message = outcome.reason)
                is SearchOutcome.Success ->
                    ToolEnvelope.Ok(
                        toolName = name,
                        // 结构化裁剪：结果条数可能把上下文撑爆，按结构裁而不是按字符切
                        payload = ToolOutputLimit.clipPayload(buildPayload(query, provider, outcome.hits)),
                    )
            }
        }

        /** 按官方搜索接口取结果：`query` + `count` */
        private suspend fun searchDeepSeek(
            apiKey: String,
            query: String,
            maxResults: Int,
        ): SearchOutcome {
            val body =
                buildJsonObject {
                    put("query", JsonPrimitive(query))
                    put("count", JsonPrimitive(maxResults))
                    // 搜索阶段只要摘要：正文留给 read_web_page 去取，
                    // 这里带上正文会让一次搜索的返回体积不可控
                    put("need_content", JsonPrimitive(false))
                }.toString()
            return postSearch(ENDPOINT_DEEPSEEK_SEARCH, apiKey, body)
        }

        /** 按搜索接口取结果：`query` + `max_results` */
        private suspend fun searchTavily(
            apiKey: String,
            query: String,
            maxResults: Int,
        ): SearchOutcome {
            val body =
                buildJsonObject {
                    put("query", JsonPrimitive(query))
                    put("max_results", JsonPrimitive(maxResults))
                    // 鉴权头是现行文档的写法；请求体里的 api_key 是旧字段，一并带上
                    // 以兼容仍只认它的账户。两处是同一个值，不会互相冲突。
                    put("api_key", JsonPrimitive(apiKey))
                }.toString()
            return postSearch(ENDPOINT_TAVILY_SEARCH, apiKey, body)
        }

        /**
         * 发一次搜索请求并解析。
         *
         * 整段（**包括建请求**）都包在 runCatching 里：`Request.Builder().url(...)`
         * 遇到非法地址会直接抛，而它是普通异常 —— 在协程里抛出就一路冒到调用方。
         * 但取消必须放行：它同样以异常形式出现，却被接住就变成了假失败。
         */
        private suspend fun postSearch(
            endpoint: String,
            apiKey: String,
            body: String,
        ): SearchOutcome =
            runCatching {
                val request =
                    Request
                        .Builder()
                        .url(endpoint)
                        .header("Authorization", "Bearer " + apiKey)
                        .header("Content-Type", "application/json")
                        .post(body.toRequestBody(JSON_MEDIA_TYPE))
                        .build()
                // 必须用 callAwait：它能在协程取消时把这次请求真正取消掉，
                // 用户点「停止」后不会继续跑到超时、也不会再写一条结果。
                client.callAwait(request).use { response ->
                    val text = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        return@use SearchOutcome.Failure(failureReason(response.code, text))
                    }
                    // 解析不出来要**报错**，不能当成「没搜到」：
                    // 静默返回空数组会让模型以为网上真的没有，而真实原因是格式变了。
                    val hits = parseHits(text) ?: return@use SearchOutcome.Failure(unparsableReason())
                    SearchOutcome.Success(hits)
                }
            }.getOrElse { e ->
                if (e is CancellationException) throw e
                PjmLogger.w(TAG, "搜索请求失败", e)
                SearchOutcome.Failure("搜索请求失败：" + (e.message ?: e.javaClass.simpleName))
            }

        /**
         * 宽容地解析结果数组。
         *
         * 两家的字段名不完全一致（数组可能叫 `results` 或 `data`，
         * 摘要可能在 `snippet` / `content` / `summary`），而且这些接口会改。
         * **单个字段取不到就填空串，不让整次调用失败** —— 一条结果少个标题，
         * 比整次搜索报错有用得多。
         *
         * @return 命中项；响应根本不像搜索结果（不是 JSON、没有结果数组）时返回 null，
         *   由调用方转成错误 —— 「解析不了」和「没搜到」必须能分辨。
         */
        private fun parseHits(body: String): List<SearchHit>? =
            runCatching {
                val root = Json.parseToJsonElement(body) as? JsonObject ?: return@runCatching null
                val items =
                    (root["results"] as? JsonArray)
                        ?: (root["data"] as? JsonArray)
                        ?: return@runCatching null
                items.mapNotNull { item ->
                    val obj = item as? JsonObject ?: return@mapNotNull null
                    SearchHit(
                        title = obj.rawText("title"),
                        url = obj.rawText("url"),
                        snippet = obj.rawText("snippet", "content", "summary"),
                    )
                }
            }.getOrElse { e ->
                // 取消不能当成「解析失败」返回 null：那样调用方会报一条假的格式错误
                if (e is CancellationException) throw e
                PjmLogger.w(TAG, "解析搜索结果失败", e)
                null
            }

        /** 响应格式和预期不符时的说明 */
        private fun unparsableReason(): String = "搜索服务返回的内容无法解析（不是预期的 JSON 结构），请检查所选服务与 Key 是否匹配。"

        /** 取对象里第一个非空文本字段；都没有就返回空串 */
        private fun JsonObject.rawText(vararg keys: String): String {
            keys.forEach { key ->
                val text = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
                // 非文本节点（数字、嵌套对象）一律跳过：宁可空着，也不能把
                // 结构化的东西硬转成字符串塞进摘要
                if (!text.isNullOrBlank()) return text
            }
            return ""
        }

        /** 组载荷：结构化字段，模型伪造不出一个「结构化字段」 */
        private fun buildPayload(
            query: String,
            provider: SearchProvider,
            hits: List<SearchHit>,
        ): JsonElement =
            buildJsonObject {
                put("query", JsonPrimitive(query.take(MAX_FIELD_CHARS)))
                put("provider", JsonPrimitive(provider.title))
                put(
                    "results",
                    buildJsonArray {
                        hits.forEach { hit ->
                            add(
                                buildJsonObject {
                                    // 逐字段限量：结果里有外部可控的长字符串（标题、摘要），
                                    // 不设上限时单条就能把载荷撑爆，结构化裁剪也就无从下手
                                    put("title", JsonPrimitive(hit.title.take(MAX_TITLE_CHARS)))
                                    put("url", JsonPrimitive(hit.url.take(MAX_URL_CHARS)))
                                    put("snippet", JsonPrimitive(hit.snippet.take(MAX_FIELD_CHARS)))
                                },
                            )
                        }
                    },
                )
            }

        /**
         * 失败的说明。
         *
         * 把服务端原文带回来：401 / 402 / 429 的原因就在里面，
         * 换成自己的话术只会让用户更困惑。
         */
        private fun failureReason(
            code: Int,
            body: String,
        ): String {
            val detail = body.take(200).trim()
            return "搜索服务返回 HTTP $code" + if (detail.isEmpty()) "" else "：$detail"
        }

        /** 配置不全时的统一错误：说清缺什么、去哪开 */
        private fun notConfigured(): ToolEnvelope.Error =
            ToolEnvelope.Error(
                toolName = name,
                message = "联网搜索未配置或未开启：请到「设置 → AI → 联网搜索」里选择服务、填入 Key 并打开开关。",
            )

        /** 一条搜索结果 */
        private data class SearchHit(
            val title: String,
            val url: String,
            val snippet: String,
        )

        /** 一次搜索请求的结果：要么拿到命中项，要么拿到给用户看的失败原因 */
        private sealed class SearchOutcome {
            /** 拿到了结果数组（可能是空的：确实没有匹配） */
            data class Success(
                val hits: List<SearchHit>,
            ) : SearchOutcome()

            /** 请求或解析失败，[reason] 直接给用户看 */
            data class Failure(
                val reason: String,
            ) : SearchOutcome()
        }

        companion object {
            private const val TAG = "WebSearchTool"

            /** 官方搜索端点（参数是 count） */
            private const val ENDPOINT_DEEPSEEK_SEARCH = "https://api.deepseek.com/v1/tools/search"

            /** 搜索端点（参数是 max_results） */
            private const val ENDPOINT_TAVILY_SEARCH = "https://api.tavily.com/search"

            private const val MIN_RESULTS = 1
            private const val MAX_RESULTS = 10
            private const val DEFAULT_RESULTS = 5

            /** 摘要字段的字符上限：一条结果的摘要本来也就几百字符 */
            private const val MAX_FIELD_CHARS = 400

            /** 标题的字符上限 */
            private const val MAX_TITLE_CHARS = 200

            /** 链接的字符上限 */
            private const val MAX_URL_CHARS = 2_000

            private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        }
    }
