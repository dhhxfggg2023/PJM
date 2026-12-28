package com.dhhxfggg.pjm.domain.ai.tool

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/**
 * 解析库内文件工具唯一认可的相对路径参数 `path`，供工具 `execute` 与 `sessionGrantFileKey` 共用。
 *
 * 只认 `list_cabinet` 返回的 `path` 相对路径，不接受显示名回退；若同时传入非空的
 * `relativePath` / `name` 且与 `path` 不一致，视为冲突夹带返回 null（调用方拒绝执行或拒绝生成免审键）。
 */
internal fun resolveCabinetPathArg(args: Map<String, JsonElement>): String? {
    val path =
        (args["path"] as? JsonPrimitive)
            ?.takeIf { it.isString }
            ?.content
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: return null
    for (alias in listOf("relativePath", "name")) {
        val raw = args[alias] ?: continue
        val aliasText = (raw as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
        if (aliasText != null && aliasText.isNotEmpty() && aliasText != path) return null
    }
    return path
}
