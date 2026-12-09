package com.dhhxfggg.pjm.domain.ai.tool

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * 工具参数 schema 的结构化构造器（B1）。
 *
 * 工具以前各自手写 `"""{"type":"object",...}"""`：拼错不会编译失败，
 * 只会在发给模型时变成「模型不调工具」，看起来能用其实是坏的。
 * 这里把 schema 变成带类型的声明：属性名、类型、必填项都在代码里显式给出，
 * 并在构造时校验 `required` 引用的属性确实存在。
 */
object ToolParameters {
    /** JSON Schema 的基本类型（OpenAI tools 参数只用到这几种） */
    enum class Type(
        val wire: String,
    ) {
        STRING("string"),
        INTEGER("integer"),
        NUMBER("number"),
        BOOLEAN("boolean"),
        ARRAY("array"),
    }

    data class Property(
        val type: Type,
        val description: String,
        /** ARRAY 的元素类型；非数组属性忽略 */
        val items: Type? = null,
    ) {
        init {
            require(type != Type.ARRAY || items != null) { "ARRAY 属性必须声明 items 元素类型" }
        }
    }

    /**
     * 构造一个 object schema。
     *
     * @param required 必填属性名；引用不存在的属性直接抛 [IllegalArgumentException]，
     *   把「拼错 required」从静默故障变成构造期失败。
     */
    fun objectSchema(
        properties: Map<String, Property>,
        required: List<String> = emptyList(),
    ): String {
        val unknown = required.filter { it !in properties }
        require(unknown.isEmpty()) { "required 引用了不存在的属性: $unknown" }
        require(properties.isNotEmpty() || required.isEmpty()) { "required 不能出现在空 schema 上" }
        return buildJsonObject {
            put("type", JsonPrimitive("object"))
            putJsonObject("properties") {
                properties.forEach { (name, prop) ->
                    putJsonObject(name) {
                        put("type", JsonPrimitive(prop.type.wire))
                        put("description", JsonPrimitive(prop.description))
                        if (prop.items != null) {
                            putJsonObject("items") { put("type", JsonPrimitive(prop.items.wire)) }
                        }
                    }
                }
            }
            if (required.isNotEmpty()) {
                putJsonArray("required") { required.forEach { add(JsonPrimitive(it)) } }
            }
        }.toString()
    }

    /** 空参数对象（无参工具用） */
    fun empty(): String = objectSchema(emptyMap())
}

/** 便捷别名，让工具声明读起来短一些 */
internal fun prop(
    type: ToolParameters.Type,
    description: String,
    items: ToolParameters.Type? = null,
): ToolParameters.Property = ToolParameters.Property(type, description, items)
