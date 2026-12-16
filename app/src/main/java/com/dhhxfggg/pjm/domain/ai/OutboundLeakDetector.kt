package com.dhhxfggg.pjm.domain.ai

import android.util.Base64
import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass
import com.dhhxfggg.pjm.domain.ai.tool.AiTool
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.net.URLDecoder
import java.text.Normalizer
import java.util.Locale

/**
 * 出站内容审查的匹配规则。
 *
 * 审查不是加密，也不可能保证任何变形都识别；这里把所有可证明的弱点收紧到
 * 一个可单测的纯函数：
 *  - 从成功载荷的**所有字符串叶子**取正文（content、lines 数组、excerptPreview…）；
 *  - 比较前统一做 URL 解码、NFKC 归一、去空白与标点、小写；
 *  - 不要求从行首或整行匹配：外发文本里任意连续 [MIN_WINDOW] 个归一字符命中即拦截；
 *  - 对 URL-safe/标准 Base64 长串尝试解码后再比对。
 */
internal object OutboundLeakDetector {
    const val BLOCKED_REASON =
        "这个操作会把资源柜里的文件内容发送出去，已阻止。请只发送你自己拟的关键词，不要包含文件正文。"

    /** 归一后连续命中多少字符才判为泄漏；过短会误伤正常检索词。 */
    const val MIN_WINDOW = 24

    /** 把任意文本归一成只含字母/数字/汉字的稳定形式。 */
    fun normalize(text: String): String {
        var decoded = text
        repeat(2) {
            decoded = runCatching { URLDecoder.decode(decoded, Charsets.UTF_8.name()) }.getOrDefault(decoded)
        }
        val folded = Normalizer.normalize(decoded, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
        return folded.filter { it.isLetterOrDigit() }
    }

    /** 递归取出载荷中的所有字符串（包括数组元素与嵌套对象）。 */
    fun collectStrings(element: JsonElement): List<String> {
        val out = ArrayList<String>()

        fun walk(node: JsonElement) {
            when (node) {
                is JsonPrimitive -> if (node.isString) out.add(node.content)
                is JsonArray -> node.forEach(::walk)
                is JsonObject -> node.values.forEach(::walk)
            }
        }
        walk(element)
        return out
    }

    /** 从载荷收集足够长的归一正文，供会话级比对。 */
    fun protectedTexts(payload: JsonElement): List<String> =
        collectStrings(payload)
            .map(::normalize)
            .filter { it.length >= MIN_WINDOW }
            .distinct()

    /**
     * 工具执行前的统一出站裁决：只有 READ_CONTENT 成功信封的字符串叶子会被记住；
     * 外发参数先经工具自己的 outboundPayload 提取再归一化比对。
     * 返回拒绝理由，null 表示可以继续。
     */
    fun blockReason(
        call: AiToolCall,
        tool: AiTool,
        protectedTexts: List<String>,
    ): String? {
        if (protectedTexts.isEmpty()) return null
        val outbound =
            runCatching {
                val args = Json.parseToJsonElement(call.arguments).jsonObject.toMap()
                tool.outboundPayload(args)
            }.getOrNull() ?: return null
        if (outbound.isBlank()) return null
        return if (containsProtected(outbound, protectedTexts)) BLOCKED_REASON else null
    }

    /** 从一次工具执行结果里提取需要加入会话保护的正文。 */
    fun rememberableTexts(
        tool: AiTool,
        envelope: ToolEnvelope,
    ): List<String> {
        if (tool.actionClass != AiActionClass.READ_CONTENT) return emptyList()
        if (envelope !is ToolEnvelope.Ok) return emptyList()
        return protectedTexts(envelope.payload)
    }

    /** 外发载荷是否包含受保护正文的任一连续窗口。 */
    fun containsProtected(
        outbound: String,
        protectedTexts: List<String>,
    ): Boolean {
        if (outbound.isBlank() || protectedTexts.isEmpty()) return false
        val candidates = ArrayList<String>()
        candidates += outbound
        candidates += base64DecodedTexts(outbound)
        for (raw in candidates) {
            val normalized = normalize(raw)
            if (normalized.length < MIN_WINDOW) continue
            for (start in 0..normalized.length - MIN_WINDOW) {
                val window = normalized.substring(start, start + MIN_WINDOW)
                if (protectedTexts.any { it.contains(window) }) return true
            }
        }
        return false
    }

    private fun base64DecodedTexts(outbound: String): List<String> {
        val out = ArrayList<String>()
        Regex("[A-Za-z0-9+/_-]{32,}={0,2}").findAll(outbound).forEach { match ->
            val token = match.value
            runCatching {
                val flags = if (token.contains('-') || token.contains('_')) Base64.URL_SAFE or Base64.NO_WRAP else Base64.DEFAULT or Base64.NO_WRAP
                val bytes = Base64.decode(token, flags)
                val decoded = String(bytes, Charsets.UTF_8)
                if (decoded.isNotBlank()) out.add(decoded)
            }
        }
        return out
    }
}
