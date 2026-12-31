package com.dhhxfggg.pjm.domain.ai

import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass
import com.dhhxfggg.pjm.domain.ai.tool.AiTool
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okio.ByteString.Companion.decodeBase64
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
                // 不止 isString：数字/布尔/对象键名同样是可能被带出去的载荷文本。
                is JsonPrimitive -> out.add(node.content)
                is JsonArray -> node.forEach(::walk)
                is JsonObject ->
                    node.forEach { (key, value) ->
                        out.add(key)
                        walk(value)
                    }
            }
        }
        walk(element)
        return out
    }

    /** 单行日志等短片段：归一化后达到这个长度即受保护（低于 24 的长窗口阈值）。 */
    internal const val SHORT_LINE_MIN = 12

    /**
     * 从载荷收集受保护正文，供会话级比对。
     *
     * 两档：
     *  - 长文本（归一化后 ≥ [MIN_WINDOW]）：整段入库，按任意连续窗口命中；
     *  - 短行（[SHORT_LINE_MIN] ≤ 长度 < [MIN_WINDOW]）：逐行入库，外发文本按「行」切分后整行匹配。
     *    旧实现把短于 24 的字段整个丢掉，多行短日志因此完全不受保护。
     */
    fun protectedTexts(payload: JsonElement): List<String> =
        collectStrings(payload)
            .flatMap { raw -> raw.lines() }
            .map(::normalize)
            .filter { it.length >= SHORT_LINE_MIN }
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
        val parsedArgs = runCatching { Json.parseToJsonElement(call.arguments) as? JsonObject }.getOrNull()
        // 解析失败 fail-closed：已读到的受保护正文在场时，畸形参数不能绕过审查
        // （即便放行，下游 executeTool 也会拒绝畸形 JSON，不会执行成功）。
        if (parsedArgs == null) return BLOCKED_REASON
        val args = parsedArgs.toMap()
        val declared = runCatching { tool.outboundPayload(args) }.getOrNull()
        // 只有真正会把参数送离本机的工具才默认扫描全部参数：
        // 本地写文件（如「把刚读到的总结存进笔记.txt」）不应被当成外发泄漏误伤。
        val isNetworkFacing =
            tool.actionClass == AiActionClass.SEARCH ||
                tool.actionClass == AiActionClass.SEND_OUT ||
                tool.actionClass == AiActionClass.DOWNLOAD
        val scansArgs = declared != null || isNetworkFacing || tool.name == "run_app_action"
        if (!scansArgs) return null
        // 工具自己声明的载荷 + 原始参数文本一起查：防止只声明 url、却把正文塞进 body/headers。
        val outbound =
            buildString {
                if (!declared.isNullOrBlank()) append(declared).append('\n')
                append(collectStrings(parsedArgs).joinToString("\n")).append('\n')
                append(call.arguments)
            }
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
            // 长文本：任意连续 MIN_WINDOW 窗口命中。
            if (normalized.length >= MIN_WINDOW) {
                for (start in 0..normalized.length - MIN_WINDOW) {
                    val window = normalized.substring(start, start + MIN_WINDOW)
                    if (protectedTexts.any { it.contains(window) }) return true
                }
            }
            // 短行：把外发文本按非字母数字切段，任一段（归一化后）等于受保护短行即命中。
            // 覆盖多行短日志被拼进 query、或换行/空格被 URL 编码掉的情形。
            val separated =
                String(
                    CharArray(raw.length) { i ->
                        val c = raw[i]
                        if (c.isLetterOrDigit()) c else ' '
                    },
                )
            val pieces = separated.split(' ')
            for (piece in pieces) {
                val p = normalize(piece)
                if (p.length < SHORT_LINE_MIN) continue
                if (protectedTexts.any { it == p }) return true
            }
            // 短行（长度 < MIN_WINDOW）：整段归一后的外发文本包含它就命中（如拼进更长的检索词）。
            if (protectedTexts.any { it.length in SHORT_LINE_MIN until MIN_WINDOW && normalized.contains(it) }) return true
        }
        return false
    }

    private fun base64DecodedTexts(outbound: String): List<String> {
        val decoded = LinkedHashSet<String>()
        // 三类变体都要扫：
        //  - 原文（普通 Base64）；
        //  - URL 解码后（query/JSON 里 %2B %2F %3D 参数被百分号编码，直接扫原文匹配不到完整 token）；
        //  - 去分隔符后（MIME 76 列折行、每几十字插空格/换行/标点，会把一条 Base64 拆成多段，
        //    逐段解码后各自不足 24 个归一字符，长文本窗口匹配就漏过）。
        val urlDecoded = percentDecoded(outbound)
        val compact = stripBase64Separators(urlDecoded)
        val compactRaw = stripBase64Separators(outbound)
        for (candidate in listOf(outbound, urlDecoded, compactRaw, compact)) {
            // 16 字符阈值覆盖「受保护短行（12..23 字符）」的 Base64 形态（约 16..32 字符）。
            Regex("[A-Za-z0-9+/_-]{16,}={0,2}").findAll(candidate).forEach { match ->
                val token = match.value
                // okio 的 Base64 解码同时接受标准与 URL-safe 字母表，纯 JVM 可执行，
                // 不再依赖 android.util.Base64（否则纯 JVM 单测无法直接驱动本分支）。
                runCatching {
                    val bytes = token.decodeBase64() ?: return@runCatching
                    val text = String(bytes.toByteArray(), Charsets.UTF_8)
                    if (text.isNotBlank()) decoded.add(text)
                }
            }
        }
        return decoded.toList()
    }

    /** 百分号解码（最多两轮，与 [normalize] 的容错口径一致）；不把 Base64 的 '+' 当作空格。 */
    private fun percentDecoded(text: String): String {
        if (text.indexOf('%') < 0) return text
        var current = text
        repeat(2) {
            current = runCatching { URLDecoder.decode(current.replace("+", "%2B"), Charsets.UTF_8.name()) }.getOrDefault(current)
        }
        return current
    }

    /** 去掉 Base64 字母表之外的字符（空白、换行、标点、零宽字符等），让被折行的 token 重新连起来。 */
    private fun stripBase64Separators(text: String): String =
        buildString(text.length) {
            for (c in text) {
                if (c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '+' || c == '/' || c == '-' || c == '_' || c == '=') append(c)
            }
        }
}
