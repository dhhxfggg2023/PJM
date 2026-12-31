package com.dhhxfggg.pjm.domain.agent.host

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString
import org.jsoup.Jsoup
import java.security.MessageDigest

/**
 * `pjm.utils.*` 与 `pjm.html.*` 的纯逻辑实现：不联网、不读写磁盘。
 *
 * HTML 只用 [Jsoup.parse] 做离线解析；**严禁** `Jsoup.connect` —— 所有网络必须走
 * [com.dhhxfggg.pjm.domain.sandbox.SandboxHttpFetcher]。单次选择限 [MAX_NODES] 个节点，
 * 每个字段都截断，防止把整页 DOM 撑进 QuickJS 的 8MB 内存。
 */
internal object HostTextTools {
    const val MAX_NODES: Int = 500
    const val MAX_FIELD_CHARS: Int = 1000
    const val MAX_TEXT_CHARS: Int = 16_000

    fun urlResolve(args: JsonObject): String {
        val base = args.stringArg("base").orEmpty().trim()
        val rel = args.stringArg("rel").orEmpty().trim()
        val baseUrl = base.toHttpUrlOrNull() ?: throw HostCallException("base 不是合法的 http/https 地址")
        val resolved = baseUrl.resolve(rel) ?: throw HostCallException("无法解析相对地址")
        return resolved.toString()
    }

    fun base64Encode(args: JsonObject): String {
        val text = args.stringArg("text") ?: throw HostCallException("缺少 text")
        if (text.length > 256 * 1024) throw HostCallException("base64Encode 输入超过上限")
        return text.toByteArray(Charsets.UTF_8).toByteString().base64()
    }

    fun base64Decode(args: JsonObject): String {
        val text = args.stringArg("text") ?: throw HostCallException("缺少 text")
        if (text.length > 512 * 1024) throw HostCallException("base64Decode 输入超过上限")
        val bytes = text.trim().decodeBase64() ?: throw HostCallException("不是合法的 Base64")
        return bytes.toByteArray().toString(Charsets.UTF_8)
    }

    fun hash(args: JsonObject): String {
        val text = args.stringArg("text") ?: throw HostCallException("缺少 text")
        val algorithm =
            when (args.stringArg("algorithm")?.lowercase()?.replace("-", "") ?: "sha256") {
                "sha256" -> "SHA-256"
                "md5" -> "MD5"
                "sha1" -> "SHA-1"
                else -> throw HostCallException("不支持的哈希算法（仅 sha256/md5/sha1）")
            }
        val digest = MessageDigest.getInstance(algorithm).digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun htmlText(args: JsonObject): String = truncate(Jsoup.parse(htmlOf(args)).text(), MAX_TEXT_CHARS)

    fun htmlSelect(args: JsonObject): String = select(htmlOf(args), args.stringArg("selector").orEmpty())

    fun select(
        html: String,
        selector: String,
    ): String {
        val trimmed = selector.trim()
        if (trimmed.isEmpty() || trimmed.length > 300) throw HostCallException("selector 不合法")
        val doc = Jsoup.parse(html)
        val nodes =
            try {
                doc.select(trimmed)
            } catch (e: RuntimeException) {
                throw HostCallException("selector 语法错误：" + (e.message ?: ""))
            }
        val out =
            buildJsonArray {
                nodes.take(MAX_NODES).forEach { node ->
                    add(
                        buildJsonObject {
                            put("text", truncate(node.text(), MAX_FIELD_CHARS))
                            put(
                                "attrs",
                                buildJsonObject {
                                    node.attributes().forEach { attr ->
                                        put(attr.key, truncate(attr.value, MAX_FIELD_CHARS))
                                    }
                                },
                            )
                            put("html", truncate(node.outerHtml(), MAX_FIELD_CHARS))
                        },
                    )
                }
            }
        return buildJsonObject {
            put("items", out)
            put("truncated", nodes.size > MAX_NODES)
        }.toString()
    }

    private fun htmlOf(args: JsonObject): String {
        val html = args.stringArg("html") ?: throw HostCallException("缺少 html")
        if (html.length > MAX_HTML_CHARS) throw HostCallException("html 超过单次解析上限（" + MAX_HTML_CHARS + " 字符）")
        return html
    }

    fun truncate(
        text: String,
        max: Int,
    ): String = if (text.length <= max) text else text.substring(0, max)

    private const val MAX_HTML_CHARS: Int = 256 * 1024

    /** 供调试/单测把选择结果转回结构。 */
    internal fun itemsOf(json: String): List<JsonObject> =
        Json
            .parseToJsonElement(json)
            .jsonObject["items"]!!
            .jsonArray
            .map { it.jsonObject }
}

/** 总线内部的可预期失败：直接转成 {ok:false,error}，不当作程序崩溃。 */
internal class HostCallException(
    message: String,
) : RuntimeException(message)
