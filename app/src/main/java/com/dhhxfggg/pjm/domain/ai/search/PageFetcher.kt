package com.dhhxfggg.pjm.domain.ai.search

import com.dhhxfggg.pjm.domain.reader.ArticleText
import com.dhhxfggg.pjm.domain.reader.TextDecoding
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.domain.util.callAwait
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 一次「按 URL 取正文」的结果。
 *
 * 刻意不在这里写用户能读的整句话：
 *  - [com.dhhxfggg.pjm.domain.ai.tool.ReadWebPageTool] 的读者是模型，
 *    它需要「页面取不到」这类完整说明；
 *  - 知识库导入的读者是用户，文案要走 `strings.xml`（还有英文）。
 *
 * 所以这里只给**稳定的分类**（[PageFetch.Failure.reason]）与**技术细节**（detail）。
 * 谁展示、怎么说，由各自的调用方决定。
 */
sealed interface PageFetch {
    /** 拿到正文。[title] 可能为空（页面没写 `<title>`）；[provider] 为 null 表示是应用自己直连抓的 */
    data class Success(
        val title: String,
        val content: String,
        val provider: SearchProvider?,
    ) : PageFetch

    /**
     * 失败。
     *
     * [detail] 是技术细节：`HTTP 401: {...}`、`HTTP 404`、`UnknownHostException` 之类。
     * 它只用于把话说得更具体，**不作为分支依据** —— 分支一律看 [reason]。
     */
    data class Failure(
        val reason: Reason,
        val detail: String? = null,
    ) : PageFetch {
        enum class Reason {
            /** 没配置联网搜索，且调用方不允许直连抓取 */
            NOT_CONFIGURED,

            /** 服务端返回了非 2xx */
            HTTP,

            /** 请求成功但正文是空的（JS 渲染、登录墙、纯图片页） */
            EMPTY,

            /** 连不上、超时、DNS 失败 */
            NETWORK,

            /** 页面太大 */
            TOO_LARGE,
        }
    }
}

/**
 * 按 URL 取网页正文 —— 全项目**唯一**的实现。
 *
 * ### 两条路径，有主次
 *  1. **服务方抓取**（DeepSeek `/tools/fetch` 或 Tavily `/extract`）：由服务方处理
 *     重定向、编码、反爬、脚本渲染，返回的是已经像正文的 Markdown。有配置就优先走它。
 *  2. **应用直连**：自己发 GET、自己抽正文。只有用户**明确要求导入某个链接**时才允许 ——
 *     这条路绕开了「联网搜索」开关，不能让模型自己触发（那等于给 AI 开了一个
 *     不受授权约束的联网口子）。
 *
 * 服务方抓取失败时，允许直连的调用方会再试一次直连：很多站点只是服务方抓不到，
 * 浏览器能打开。两条都失败时返回**服务方**的失败原因 —— 那通常更具体（401 还是 404）。
 */
@Singleton
class PageFetcher
    @Inject
    constructor(
        private val searchAccess: SearchAccessResolver,
    ) {
        // 两个超时各管一段：connectTimeout 管「连不上」，callTimeout 管「连上了但很久
        // 都没完整结束」。整体上限比只卡读超时更符合用户预期。
        private val client =
            OkHttpClient
                .Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .callTimeout(20, TimeUnit.SECONDS)
                .build()

        /**
         * 取一次正文。
         *
         * @param allowDirectFallback 是否允许在「没配置搜索」或「服务方失败」时由应用直连。
         *   模型工具必须传 false；用户主动导入链接时传 true。
         */
        suspend fun fetch(
            url: HttpUrl,
            allowDirectFallback: Boolean,
        ): PageFetch {
            val access = searchAccess.resolve()
            val providerResult =
                if (access == null) {
                    PageFetch.Failure(PageFetch.Failure.Reason.NOT_CONFIGURED)
                } else {
                    withContext(Dispatchers.IO) {
                        runCatching { fetchViaProvider(access, url) }
                            .getOrElse { e ->
                                // 取消不是失败：原样抛出，协程才会被标记为已取消
                                if (e is CancellationException) throw e
                                PjmLogger.w(TAG, "抓取网页失败", e)
                                PageFetch.Failure(
                                    PageFetch.Failure.Reason.NETWORK,
                                    e.message ?: e.javaClass.simpleName,
                                )
                            }
                    }
                }
            if (providerResult is PageFetch.Success) return providerResult
            if (!allowDirectFallback) return providerResult
            // 直连也失败时保留服务方的原因：401 / 402 / 429 的说明比「连不上」有用得多
            val direct = withContext(Dispatchers.IO) { DirectPageFetch.get(client, url) }
            return if (direct is PageFetch.Success) direct else providerResult
        }

        /** 按配置的服务方取正文 */
        private suspend fun fetchViaProvider(
            access: SearchAccess,
            url: HttpUrl,
        ): PageFetch {
            val target = url.toString()
            return when (access.provider) {
                // 官方抓取接口：`url` 进，`title` + Markdown 正文出
                SearchProvider.DEEPSEEK -> {
                    val body = buildJsonObject { put("url", JsonPrimitive(target)) }.toString()
                    post(access.fetchUrl, access.apiKey, body) { text ->
                        val root = Json.parseToJsonElement(text) as? JsonObject
                        val content = root?.rawText("content").orEmpty()
                        // 成功码但正文为空，等价于「没读到东西」。当成成功返回空正文会让
                        // 模型以为这页真的是空的，所以这里明确报失败。
                        if (content.isBlank()) {
                            PageFetch.Failure(PageFetch.Failure.Reason.EMPTY)
                        } else {
                            PageFetch.Success(
                                title = root?.rawText("title").orEmpty(),
                                content = content,
                                provider = SearchProvider.DEEPSEEK,
                            )
                        }
                    }
                }

                // 提取接口：`urls` 进，`results[0].raw_content` 出
                SearchProvider.TAVILY -> {
                    val body =
                        buildJsonObject {
                            put("urls", JsonArray(listOf(JsonPrimitive(target))))
                            // Key 只放鉴权头：body 里再塞一份只会多一处明文凭据
                        }.toString()
                    post(access.fetchUrl, access.apiKey, body) { text ->
                        val root = Json.parseToJsonElement(text) as? JsonObject
                        val first = (root?.get("results") as? JsonArray)?.firstOrNull() as? JsonObject
                        val content = first?.rawText("raw_content").orEmpty()
                        if (first == null || content.isBlank()) {
                            // 提取失败时正文为空，真正的原因在 failed_results 里
                            val failed = (root?.get("failed_results") as? JsonArray)?.firstOrNull() as? JsonObject
                            val reason = failed?.rawText("error").orEmpty()
                            PageFetch.Failure(
                                PageFetch.Failure.Reason.EMPTY,
                                reason.ifBlank { null },
                            )
                        } else {
                            PageFetch.Success(
                                title = first.rawText("title").orEmpty(),
                                content = content,
                                provider = SearchProvider.TAVILY,
                            )
                        }
                    }
                }
            }
        }

        /**
         * 发一次抓取请求并按各家格式解析。
         *
         * 整段（**包括建请求**）都包在 runCatching 里：`Request.Builder().url(...)`
         * 遇到非法地址会直接抛，而它是普通异常 —— 在协程里抛出就一路冒到调用方。
         * 但取消必须放行：它同样以异常形式出现，却被接住就变成了假失败。
         */
        private suspend fun post(
            endpoint: String,
            apiKey: String,
            body: String,
            parse: (String) -> PageFetch,
        ): PageFetch =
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
                        PageFetch.Failure(
                            PageFetch.Failure.Reason.HTTP,
                            "HTTP " + response.code + if (text.isBlank()) "" else ": " + text.take(200).trim(),
                        )
                    } else {
                        parse(text)
                    }
                }
            }.getOrElse { e ->
                if (e is CancellationException) throw e
                PjmLogger.w(TAG, "抓取网页请求失败", e)
                PageFetch.Failure(PageFetch.Failure.Reason.NETWORK, e.message ?: e.javaClass.simpleName)
            }

        /** 取对象里第一个非空文本字段；都没有就返回空串 */
        private fun JsonObject.rawText(vararg keys: String): String {
            keys.forEach { key ->
                val text = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
                if (!text.isNullOrBlank()) return text
            }
            return ""
        }

        companion object {
            private const val TAG = "PageFetcher"

            private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        }
    }

/**
 * 应用自己直连抓网页。
 *
 * ### 它解决什么问题
 * 用户没配联网搜索、或者服务方抓不到某个站点时，仍然要能把一篇文章存进知识库。
 * 代价是只能拿到服务端渲染出来的 HTML：靠 JS 渲染的内容、登录墙后面的内容都拿不到。
 *
 * ### 为什么可以直连
 * 这条路径**只由用户的手动操作触发**（在资料弹窗里粘贴链接后点导入），
 * 不是模型可以调用的工具 —— 否则等于给 AI 开了一个不受「联网搜索」开关约束的出口。
 */
internal object DirectPageFetch {
    /** 响应体上限：一篇文章远用不到这么多，超过基本是选错了链接 */
    private const val MAX_BYTES = 6L * 1024 * 1024

    /** 站点普遍按 UA 分流：默认的 `okhttp/x` 会被直接 403 */
    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14; Pixel 6) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

    private const val ACCEPT =
        "text/html,application/xhtml+xml,application/xml;q=0.9,text/plain;q=0.8,*/*;q=0.5"

    private const val MAX_REDIRECTS = 5

    private val REDIRECT_CODES = setOf(300, 301, 302, 303, 307, 308)

    suspend fun get(
        client: OkHttpClient,
        url: HttpUrl,
    ): PageFetch =
        runCatching {
            // 直连是应用自己发请求：必须手动跟随跳转，每一跳都重新过 WebUrlGuard。
            // 交给 OkHttp 自动跳转的话，公网地址 302 到 127.0.0.1 就绕过了入口检查。
            val noRedirect = client.newBuilder().followRedirects(false).build()
            var current = url
            var redirects = 0
            var result: PageFetch? = null
            while (result == null) {
                val request =
                    Request
                        .Builder()
                        .url(current)
                        .header("User-Agent", USER_AGENT)
                        .header("Accept", ACCEPT)
                        .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                        .build()
                noRedirect.callAwait(request).use { response ->
                    if (response.code in REDIRECT_CODES) {
                        if (++redirects > MAX_REDIRECTS) throw java.io.IOException("重定向次数过多")
                        val location = response.header("Location") ?: throw java.io.IOException("重定向缺少 Location")
                        val next = current.resolve(location) ?: throw java.io.IOException("重定向目标无法解析")
                        when (val verdict = WebUrlGuard.check(next.toString())) {
                            is WebUrlGuard.Verdict.Ok -> current = verdict.url
                            is WebUrlGuard.Verdict.Rejected ->
                                return@runCatching PageFetch.Failure(
                                    PageFetch.Failure.Reason.NETWORK,
                                    "重定向到不安全的地址：" + verdict.host.orEmpty(),
                                )
                        }
                    } else {
                        result = readResponse(response)
                    }
                }
            }
            result
        }.getOrElse { e ->
            if (e is CancellationException) throw e
            PjmLogger.w("DirectPageFetch", "直连抓取失败", e)
            PageFetch.Failure(PageFetch.Failure.Reason.NETWORK, e.message ?: e.javaClass.simpleName)
        }

    /** 读一次已经落地的响应（非 3xx）；跳转由 [get] 的循环处理 */
    private fun readResponse(response: okhttp3.Response): PageFetch {
        if (!response.isSuccessful) {
            return PageFetch.Failure(PageFetch.Failure.Reason.HTTP, "HTTP " + response.code)
        }
        val body = response.body ?: return PageFetch.Failure(PageFetch.Failure.Reason.EMPTY)
        val bytes = readCapped(body.byteStream(), MAX_BYTES) ?: return PageFetch.Failure(PageFetch.Failure.Reason.TOO_LARGE)
        val raw = TextDecoding.decode(bytes)
        val mime = body.contentType()?.toString().orEmpty()
        val looksHtml = mime.contains("html") || mime.contains("xml") || raw.trimStart().startsWith("<")
        val extracted =
            if (looksHtml) {
                ArticleText.extract(raw)
            } else {
                // 纯文本 / Markdown：不用抽，本来就是正文
                ArticleText.Extracted(title = null, text = raw.trim())
            }
        return if (extracted.text.isBlank()) {
            PageFetch.Failure(PageFetch.Failure.Reason.EMPTY)
        } else {
            PageFetch.Success(
                title = extracted.title.orEmpty(),
                content = extracted.text,
                provider = null,
            )
        }
    }

    /**
     * 限长读取。
     *
     * 不能直接 `readBytes()`：响应体是流式解压出来的，
     * 一个「6MB 的 HTML」解压后可能是几百 MB，先读进内存再判断就晚了。
     * 超限返回 null（由调用方翻译成 TOO_LARGE）。
     */
    private fun readCapped(
        input: InputStream,
        max: Long,
    ): ByteArray? {
        val out = ByteArrayOutputStream(64 * 1024)
        val buffer = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > max) return null
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }
}
