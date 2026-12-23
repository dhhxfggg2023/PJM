package com.dhhxfggg.pjm.domain.plugin.ipc

import com.dhhxfggg.pjm.domain.util.UiText
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * [UiText] 的轻量 IPC 编码：同一 APK 的各进程资源 id 一致，
 * 远端把资源 id 与参数传回主进程，由主进程按当前语言解析。
 *
 * 全部 [UiText] 形态与三种 [UiText.Param] 都可无损往返：
 * 插件进程产出的错误文案（模板 + 嵌套片段）跨进程后仍按主进程当前语言渲染。
 */
object UiTextWire {
    fun encode(text: UiText): String = toJson(text).toString()

    fun decode(raw: String): UiText? {
        val obj = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return null
        return fromJson(obj)
    }

    private fun toJson(text: UiText): JsonObject =
        when (text) {
            is UiText.DynamicString ->
                buildJsonObject {
                    put("t", JsonPrimitive("d"))
                    put("v", JsonPrimitive(text.value))
                }
            is UiText.StringResource ->
                buildJsonObject {
                    put("t", JsonPrimitive("s"))
                    put("id", JsonPrimitive(text.resId))
                    put("a", buildJsonArray { text.argList.forEach { add(argToJson(it)) } })
                }
            is UiText.Template ->
                buildJsonObject {
                    put("t", JsonPrimitive("p"))
                    put("id", JsonPrimitive(text.resId))
                    put("a", buildJsonArray { text.paramList.forEach { add(paramToJson(it)) } })
                }
            is UiText.Concat ->
                buildJsonObject {
                    put("t", JsonPrimitive("c"))
                    put("a", buildJsonArray { text.partList.forEach { add(toJson(it)) } })
                }
            is UiText.Clamp ->
                buildJsonObject {
                    put("t", JsonPrimitive("k"))
                    put("in", toJson(text.inner))
                    put("n", JsonPrimitive(text.maxChars))
                }
            is UiText.Join ->
                buildJsonObject {
                    put("t", JsonPrimitive("j"))
                    put("items", buildJsonArray { text.items.forEach { add(JsonPrimitive(it)) } })
                    put("sep", JsonPrimitive(text.separatorRes))
                }
        }

    private fun argToJson(arg: Any): JsonElement =
        when (arg) {
            is UiText -> toJson(arg)
            is Int -> JsonPrimitive(arg)
            is Long -> JsonPrimitive(arg)
            is Boolean -> JsonPrimitive(arg)
            else -> JsonPrimitive(arg.toString())
        }

    private fun paramToJson(param: UiText.Param): JsonElement =
        when (param) {
            is UiText.Param.Literal ->
                buildJsonObject {
                    put("k", JsonPrimitive("l"))
                    put("v", JsonPrimitive(param.value))
                }
            is UiText.Param.Number ->
                buildJsonObject {
                    put("k", JsonPrimitive("n"))
                    put("v", JsonPrimitive(param.value))
                }
            is UiText.Param.Nested ->
                buildJsonObject {
                    put("k", JsonPrimitive("t"))
                    put("v", toJson(param.text))
                }
        }

    private fun fromJson(obj: JsonObject): UiText? {
        val kind = (obj["t"] as? JsonPrimitive)?.contentOrNull ?: return null
        return when (kind) {
            "d" -> UiText.DynamicString((obj["v"] as? JsonPrimitive)?.contentOrNull.orEmpty())
            "s" -> {
                val id = (obj["id"] as? JsonPrimitive)?.intOrNull ?: return null
                val args = (obj["a"] as? JsonArray)?.mapNotNull(::argFromJson).orEmpty().toTypedArray()
                UiText.StringResource(id, *args)
            }
            "p" -> {
                val id = (obj["id"] as? JsonPrimitive)?.intOrNull ?: return null
                val params = (obj["a"] as? JsonArray)?.mapNotNull(::paramFromJson).orEmpty().toTypedArray()
                UiText.Template(id, *params)
            }
            "c" -> {
                val parts = (obj["a"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let(::fromJson) }.orEmpty()
                UiText.Concat(*parts.toTypedArray())
            }
            "k" -> {
                val inner = (obj["in"] as? JsonObject)?.let(::fromJson) ?: return null
                val n = (obj["n"] as? JsonPrimitive)?.intOrNull ?: return null
                UiText.Clamp(inner, n)
            }
            "j" -> {
                val items = (obj["items"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
                val sep = (obj["sep"] as? JsonPrimitive)?.intOrNull ?: return null
                UiText.Join(items, sep)
            }
            else -> null
        }
    }

    private fun argFromJson(element: JsonElement): Any? =
        when (element) {
            is JsonObject -> fromJson(element)
            is JsonNull -> null
            is JsonPrimitive ->
                when {
                    element.isString -> element.content
                    else -> element.content.toLongOrNull()?.let { v -> if (v in Int.MIN_VALUE..Int.MAX_VALUE) v.toInt() else v } ?: element.content
                }
            else -> null
        }

    private fun paramFromJson(element: JsonElement): UiText.Param? {
        val obj = element as? JsonObject ?: return null
        return when ((obj["k"] as? JsonPrimitive)?.contentOrNull) {
            "l" -> UiText.Param.Literal((obj["v"] as? JsonPrimitive)?.contentOrNull.orEmpty())
            "n" -> UiText.Param.Number((obj["v"] as? JsonPrimitive)?.intOrNull ?: return null)
            "t" -> UiText.Param.Nested((obj["v"] as? JsonObject)?.let(::fromJson) ?: return null)
            else -> null
        }
    }
}
