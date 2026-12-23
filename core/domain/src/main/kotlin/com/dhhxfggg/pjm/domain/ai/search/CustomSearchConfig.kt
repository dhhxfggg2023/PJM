package com.dhhxfggg.pjm.domain.ai.search

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URLEncoder

/** 自定义搜索接口的鉴权方式；只有 Key 有值时才发送对应请求头。 */
enum class CustomAuth {
    NONE,
    BEARER,
    X_API_KEY,
    X_SUBSCRIPTION_TOKEN,
    ;

    /** 该鉴权方式需要请求头里带 Key */
    val sendsKey: Boolean get() = this != NONE
}

/** 自定义搜索接口的请求方法 */
enum class CustomMethod { GET, POST }

/**
 * 自定义搜索接口的协议描述。
 *
 * URL 模板在 [SearchSettings.endpoint] 里，其余字段各自描述请求与响应：
 *  - [bodyTemplate] 只对 POST 生效；GET 不带请求体；
 *  - [resultsPath] 是响应里**结果数组**的路径，取不到数组按解析失败处理（不当成空结果）；
 *  - 标题 / 链接 / 摘要路径逐条在结果项上取值，缺失按空串，链接为空的条目丢弃。
 *
 * 路径语法：点号分隔，对象按 key、数组按非负下标（如 `data.web`、`data.0.items`）；
 * 不支持 key 里含点号的情况。
 */
data class CustomSearchConfig(
    val auth: CustomAuth = CustomAuth.BEARER,
    val method: CustomMethod = CustomMethod.POST,
    val bodyTemplate: String = DEFAULT_BODY_TEMPLATE,
    val resultsPath: String = "results",
    val titlePath: String = "title",
    val urlPath: String = "url",
    val snippetPath: String = "snippet",
) {
    /** 模板与字段路径的所有问题项（空列表 = 结构合法） */
    fun issues(endpoint: String?): List<CustomIssue> = CustomSearchProtocol.issues(this, endpoint)

    /**
     * 是否必须填写 Key：选了带鉴权的请求头，或地址模板 / 请求体模板里用了 `{{apiKey}}`。
     * 鉴权为 NONE 且实际发送的模板未引用 Key 时，不填 Key 也能用（GET 不发送请求体，故只看地址模板）。
     */
    fun requiresKey(endpoint: String?): Boolean =
        auth.sendsKey ||
            endpoint.orEmpty().contains(CustomSearchProtocol.API_KEY) ||
            (method == CustomMethod.POST && bodyTemplate.contains(CustomSearchProtocol.API_KEY))

    companion object {
        const val DEFAULT_BODY_TEMPLATE = """{"query":"{{query}}","count":{{count}}}"""

        const val DEFAULT_RESULTS_PATH = "results"
        const val DEFAULT_TITLE_PATH = "title"
        const val DEFAULT_URL_PATH = "url"
        const val DEFAULT_SNIPPET_PATH = "snippet"
    }
}

/** 自定义搜索配置里哪一项有问题；界面据此在对应输入框下显示错误 */
enum class CustomIssue {
    URL_TEMPLATE_MISSING,
    URL_TEMPLATE_INVALID,
    BODY_TEMPLATE_INVALID_JSON,
    RESULTS_PATH_INVALID,
    TITLE_PATH_INVALID,
    URL_PATH_INVALID,
    SNIPPET_PATH_INVALID,
}

/** 自定义搜索协议的纯函数实现：模板代入、JSON 转义、点号路径求值、校验。 */
object CustomSearchProtocol {
    const val QUERY = "{{query}}"
    const val COUNT = "{{count}}"
    const val API_KEY = "{{apiKey}}"

    /** 校验用的示例值：故意带上引号、反斜杠与中文，确保转义问题在保存前就暴露 */
    private const val SAMPLE_QUERY = "sample query \"quoted\"\\中文"
    private const val SAMPLE_KEY = "sample-key"
    private const val SAMPLE_COUNT = 5

    private val PLACEHOLDER = Regex("""\{\{(query|count|apiKey)\}\}""")
    private val PATH = Regex("""^[^\s.]+(\.[^\s.]+)*$""")

    /**
     * GET 地址模板代入：`{{query}}` / `{{apiKey}}` 做 URL 编码，`{{count}}` 变为整数。
     * 单趟替换：值里出现的占位符文本不会被二次代入。
     */
    fun renderUrl(
        template: String,
        query: String,
        count: Int,
        apiKey: String,
    ): String =
        PLACEHOLDER.replace(template) { match ->
            when (match.groupValues[1]) {
                "query" -> urlEncode(query)
                "count" -> count.toString()
                "apiKey" -> urlEncode(apiKey)
                else -> match.value
            }
        }

    /**
     * POST 请求体代入：`{{query}}` / `{{apiKey}}` 做 JSON 字符串转义（不含两侧引号，
     * 模板里自己保留引号），`{{count}}` 变为整数。单趟替换，避免值里的占位符被二次代入。
     */
    fun renderBody(
        template: String,
        query: String,
        count: Int,
        apiKey: String,
    ): String =
        PLACEHOLDER.replace(template) { match ->
            when (match.groupValues[1]) {
                "query" -> jsonEscaped(query)
                "count" -> count.toString()
                "apiKey" -> jsonEscaped(apiKey)
                else -> match.value
            }
        }

    /** UTF-8 百分号编码；空格用 %20 而不是 +，在路径与查询串里都稳妥 */
    fun urlEncode(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    /** JSON 字符串片段（去掉外层引号），供模板里已写引号的位置嵌入 */
    fun jsonEscaped(value: String): String = JsonPrimitive(value).toString().removeSurrounding("\"")

    /** 点号路径求值：对象按 key、数组按非负下标；取不到返回 null */
    fun resolvePath(
        root: JsonElement,
        path: String,
    ): JsonElement? {
        var current: JsonElement = root
        for (segment in path.split('.')) {
            if (segment.isEmpty()) return null
            current =
                when (current) {
                    is JsonObject -> current[segment] ?: return null
                    is JsonArray -> {
                        val index = segment.toIntOrNull() ?: return null
                        if (index < 0 || index >= current.size) return null
                        current[index]
                    }
                    else -> return null
                }
        }
        return current
    }

    /** 按路径取字符串字段；缺失或不是字符串时返回空串 */
    fun textAt(
        root: JsonElement,
        path: String,
    ): String {
        val element = resolvePath(root, path.trim())
        return (element as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
    }

    /** 路径语法：非空、点号分隔、每段非空且不含空白 */
    fun isValidPath(path: String): Boolean = PATH.matches(path)

    /** 模块外（界面即时校验 / `:app` 搜索配置页）也会调用，故公开而非 internal。 */
    fun issues(
        config: CustomSearchConfig,
        endpoint: String?,
    ): List<CustomIssue> {
        val issues = mutableListOf<CustomIssue>()
        urlTemplateIssue(endpoint)?.let { issues += it }
        if (config.method == CustomMethod.POST) {
            bodyTemplateIssue(config)?.let { issues += it }
        }
        if (!isValidPath(config.resultsPath.trim())) issues += CustomIssue.RESULTS_PATH_INVALID
        if (!isValidPath(config.titlePath.trim())) issues += CustomIssue.TITLE_PATH_INVALID
        if (!isValidPath(config.urlPath.trim())) issues += CustomIssue.URL_PATH_INVALID
        if (!isValidPath(config.snippetPath.trim())) issues += CustomIssue.SNIPPET_PATH_INVALID
        return issues
    }

    /** 请求地址模板的问题（用于地址弹窗的即时校验）；null = 有效 */
    fun urlTemplateIssue(endpoint: String?): CustomIssue? {
        val template = endpoint.orEmpty().trim()
        if (template.isEmpty()) return CustomIssue.URL_TEMPLATE_MISSING
        val rendered = renderUrl(template, SAMPLE_QUERY, SAMPLE_COUNT, SAMPLE_KEY)
        return if (rendered.contains("{{") || rendered.contains("}}") || !isValidHttpUrl(rendered)) {
            CustomIssue.URL_TEMPLATE_INVALID
        } else {
            null
        }
    }

    /** POST 请求体模板代入示例值后是否合法 JSON；仅 POST 生效，null = 有效/不适用 */
    fun bodyTemplateIssue(config: CustomSearchConfig): CustomIssue? {
        if (config.method != CustomMethod.POST) return null
        val body = renderBody(config.bodyTemplate, SAMPLE_QUERY, SAMPLE_COUNT, SAMPLE_KEY)
        return if (isValidJson(body)) null else CustomIssue.BODY_TEMPLATE_INVALID_JSON
    }

    private fun isValidJson(text: String): Boolean = runCatching { Json.parseToJsonElement(text) }.isSuccess
}

/** 只有 http / https 且主机名非空的地址才算有效服务地址 */
fun isValidHttpUrl(raw: String): Boolean {
    val url = raw.trim().toHttpUrlOrNull() ?: return false
    return url.scheme == "http" || url.scheme == "https"
}
