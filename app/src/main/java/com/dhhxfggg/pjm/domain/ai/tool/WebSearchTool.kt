package com.dhhxfggg.pjm.domain.ai.tool

import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.ai.ToolOutputLimit
import com.dhhxfggg.pjm.domain.ai.search.SearchAccess
import com.dhhxfggg.pjm.domain.ai.search.SearchAccessResolver
import com.dhhxfggg.pjm.domain.ai.search.SearchApi
import com.dhhxfggg.pjm.domain.ai.search.SearchHit
import com.dhhxfggg.pjm.domain.ai.search.SearchParseResult
import com.dhhxfggg.pjm.domain.ai.search.SearchProvider
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.domain.util.callAwait
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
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
 * 没开启、没选服务或配置不全时**绝不编造任何结果** —— 若这里返回一段看似合理的
 * 内容，用户会以为真的搜到了。报错并把「去哪开」说清楚，才是用户能自己修好的失败。
 *
 * 各家请求报文与响应解析都在 [SearchApi]（纯函数）；这里只负责读参数、发 HTTP、组装载荷。
 * 超时：connect 10s、整体 call 20s，统一走 callAwait 以支持取消。
 */
@Singleton
class WebSearchTool
    @Inject
    constructor(
        private val searchAccess: SearchAccessResolver,
    ) : AiTool {
        // 两个超时各管一段：connectTimeout 管「连不上」，callTimeout 管「连上了但很久
        // 都没完整结束」。整体上限比只卡读超时更符合用户预期。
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
            // 凭据由 Resolver 统一解析：DeepSeek 会复用当前官方对话服务的 Key，
            // 其余服务用自己的 Key / 地址。解析不到时不去请求，也不返回看似空的「结果」。
            val access = searchAccess.resolve() ?: return notConfigured()
            val outcome = request(access, query, maxResults)
            return when (outcome) {
                is SearchParseResult.Failure -> ToolEnvelope.Error(toolName = name, message = outcome.reason)
                is SearchParseResult.Success ->
                    ToolEnvelope.Ok(
                        toolName = name,
                        // 结构化裁剪：结果条数可能把上下文撑爆，按结构裁而不是按字符切
                        payload = ToolOutputLimit.clipPayload(buildPayload(query, access.provider, outcome.hits)),
                    )
            }
        }

        /**
         * 发一次搜索请求并用 [SearchApi] 解析。
         *
         * 整段（**包括建请求**）都包在 runCatching 里：`Request.Builder().url(...)`
         * 遇到非法地址会直接抛。但取消必须放行：它同样以异常形式出现，不能被接住变成假失败。
         * HTTP 非 2xx 保留状态码 + 原文片段；403 的 SearXNG 额外提示启用 JSON 格式。
         */
        private suspend fun request(
            access: SearchAccess,
            query: String,
            maxResults: Int,
        ): SearchParseResult =
            runCatching {
                val spec = SearchApi.buildRequest(access, query, maxResults)
                val builder = Request.Builder().url(spec.url)
                spec.headers.forEach { (name, value) -> builder.header(name, value) }
                val body = spec.body
                if (body != null) {
                    builder.post(body.toRequestBody(JSON_MEDIA_TYPE))
                } else {
                    builder.get()
                }
                // 必须用 callAwait：它能在协程取消时把这次请求真正取消掉，
                // 用户点「停止」后不会继续跑到超时、也不会再写一条结果。
                client.callAwait(builder.build()).use { response ->
                    val text = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        SearchParseResult.Failure(SearchApi.httpFailureReason(access.provider, response.code, text))
                    } else {
                        SearchApi.parse(access, text)
                    }
                }
            }.getOrElse { e ->
                if (e is CancellationException) throw e
                PjmLogger.w(TAG, "搜索请求失败", e)
                SearchParseResult.Failure("搜索请求失败：" + (e.message ?: e.javaClass.simpleName))
            }

        /**
         * 连通性自检：用当前保存的配置发一次最小请求，返回给用户看的结论。
         * 与模型调用无关，只验证「地址 + Key + 协议」这套配置能否真的搜到东西。
         */
        suspend fun testConnection(): SearchTestOutcome =
            withContext(Dispatchers.IO) {
                val access =
                    searchAccess.resolve()
                        ?: return@withContext SearchTestOutcome.NotConfigured
                when (val outcome = request(access, "test", 1)) {
                    is SearchParseResult.Success -> SearchTestOutcome.Success(access.provider.title, outcome.hits.size)
                    is SearchParseResult.Failure -> SearchTestOutcome.Failure(outcome.reason)
                }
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

        /** 配置不全时的统一错误：说清缺什么、去哪配（不再只提某两家服务） */
        private fun notConfigured(): ToolEnvelope.Error =
            ToolEnvelope.Error(
                toolName = name,
                message =
                    "联网搜索不可用：请到「设置 → AI → 联网搜索」里选择搜索服务，并填写它需要的地址或 Key。" +
                        "DeepSeek 官方搜索可复用当前官方对话服务的 Key；有搜索专用 Key 或自建服务时按所选服务填写。" +
                        "填好后打开开关即可使用。",
            )

        companion object {
            private const val TAG = "WebSearchTool"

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
