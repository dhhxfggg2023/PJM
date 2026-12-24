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
    // 安全边界：工具执行与审批键必须只认同一个 path 字段。
    // 模型若同时传 path=a.txt 与 name=secret.txt，绝不能按 a.txt 放行、按 name 读 secret.txt。
    // 因此：同时出现多个非空路径别名时，给每个别名各自记账（取并集之外的组合键），
    // 任何一份参数的授权都无法覆盖另一份；而单 path 调用保持 `工具名|path` 兼容既有授权。
    val paths =
        runCatching {
            val args = Json.parseToJsonElement(call.arguments).jsonObject
            listOf("path", "relativePath", "name")
                .mapNotNull { key ->
                    (args[key] as? JsonPrimitive)?.content?.trim()?.takeIf { it.isNotEmpty() }
                }.distinct()
        }.getOrNull().orEmpty()
    if (paths.isEmpty()) return tool.name
    if (paths.size == 1) return tool.name + "|" + paths.single()
    return tool.name + "|" + paths.sorted().joinToString("|")
}
