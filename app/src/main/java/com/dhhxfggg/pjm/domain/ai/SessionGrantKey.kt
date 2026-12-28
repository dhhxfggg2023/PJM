package com.dhhxfggg.pjm.domain.ai

import com.dhhxfggg.pjm.domain.ai.tool.AiTool
import com.dhhxfggg.pjm.domain.ai.tool.SessionGrantScope
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/**
 * 「本会话内不再询问」的授权键（唯一计算入口，审批记键与免审判键共用）。
 *
 * [SessionGrantScope.PER_TOOL] 工具按工具名记账；[SessionGrantScope.PER_CABINET_FILE] 工具
 * 按实体权威 `relativePath` 记账（`工具名|relativePath`）。
 *
 * 声明按文件绑定却无法解析出库内实体（参数非法、冲突或路径不在库中）时返回 **null**，
 * 绝不退回工具名 —— 否则一次畸形调用反而会把整个工具的免审权限放宽。
 */
internal suspend fun sessionGrantKey(
    tool: AiTool,
    call: AiToolCall,
): String? =
    when (tool.sessionGrantScope) {
        SessionGrantScope.PER_CABINET_FILE -> {
            val args = runCatching { Json.parseToJsonElement(call.arguments).jsonObject.toMap() }.getOrNull() ?: return null
            val resolved =
                try {
                    tool.sessionGrantFileKey(args)
                } catch (c: CancellationException) {
                    throw c
                } catch (e: Exception) {
                    null
                }
            val canonicalRelativePath = resolved?.takeIf { it.isNotBlank() } ?: return null
            "${tool.name}|$canonicalRelativePath"
        }
        SessionGrantScope.PER_TOOL -> tool.name
    }
