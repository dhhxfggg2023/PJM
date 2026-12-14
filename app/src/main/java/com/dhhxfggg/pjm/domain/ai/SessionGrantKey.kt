package com.dhhxfggg.pjm.domain.ai

import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass
import com.dhhxfggg.pjm.domain.ai.tool.AiTool
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * 「本会话内不再询问」的授权键。
 *
 * 只读正文按**具体文件**记账：批准读过 a.txt，不等于允许静默读 b.txt。
 * 其余类别仍按工具名记账 —— 检索词/目标实例每次不同，按实例记等于永不生效。
 *
 * 解析失败或没有路径参数时退回工具名：宁可让授权范围略宽（该工具本来
 * 就由用户在这次批准里放行），也不要因为少一个字段就完全不能记住。
 */
internal fun sessionGrantKey(
    tool: AiTool,
    call: AiToolCall,
): String {
    if (tool.actionClass != AiActionClass.READ_CONTENT) return tool.name
    val path =
        runCatching {
            val args = Json.parseToJsonElement(call.arguments).jsonObject
            listOf("path", "relativePath", "name")
                .firstNotNullOfOrNull { key ->
                    (args[key] as? JsonPrimitive)?.content?.trim()?.takeIf { it.isNotEmpty() }
                }
        }.getOrNull()
    return if (path == null) tool.name else tool.name + "|" + path
}
