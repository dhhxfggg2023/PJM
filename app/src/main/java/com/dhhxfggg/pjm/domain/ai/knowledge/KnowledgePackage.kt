package com.dhhxfggg.pjm.domain.ai.knowledge

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/**
 * 知识包的导出 / 导入格式。
 *
 * ### 为什么导出的是**原文**而不是元数据
 * 知识库的元数据（[KnowledgeDoc]）里只有标题与大小，原文在各自一个文件里。
 * 只导元数据的包搬过去等于一堆打不开的条目 —— 换台手机就全成了空壳。
 * 所以包里逐份带正文。
 *
 * ### 为什么导入时重新分配 id
 * 导出方的 id 是它自己的 UUID，拿到另一台机器上会和那边的文件重名冲突。
 * 导入走 [KnowledgeStore.addDocument] 重新起 id、重新切块 ——
 * 切块是派生数据，不该跟着包走。
 */
object KnowledgePackage {
    const val FORMAT = "pjm.knowledge"

    const val VERSION = 1

    /**
     * 包里的一份资料。
     *
     * @property source text / file / url，只用于展示与回溯来源
     * @property enabled 导出时是否启用；导入时沿用（用户停用的那几份不会被偷偷打开）
     */
    data class Doc(
        val title: String,
        val text: String,
        val source: String = "text",
        val enabled: Boolean = true,
    )

    fun encode(
        docs: List<Doc>,
        exportedAt: Long = System.currentTimeMillis(),
    ): String =
        buildJsonObject {
            put("format", JsonPrimitive(FORMAT))
            put("version", JsonPrimitive(VERSION))
            put("exportedAt", JsonPrimitive(exportedAt))
            put(
                "docs",
                buildJsonArray {
                    docs.forEach { doc ->
                        add(
                            buildJsonObject {
                                put("title", JsonPrimitive(doc.title))
                                put("text", JsonPrimitive(doc.text))
                                put("source", JsonPrimitive(doc.source))
                                put("enabled", JsonPrimitive(doc.enabled))
                            },
                        )
                    }
                },
            )
        }.toString()

    /** 解析一个知识包；不是这个格式（或版本读不懂）时返回 null */
    fun decode(raw: String?): List<Doc>? {
        if (raw.isNullOrBlank()) return null
        val root = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return null
        if ((root["format"] as? JsonPrimitive)?.contentOrNull != FORMAT) return null
        val version = (root["version"] as? JsonPrimitive)?.longOrNull ?: return null
        if (version != VERSION.toLong()) return null
        val docs = root["docs"] as? JsonArray ?: return null
        return docs.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val title = (obj["title"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            val text = (obj["text"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            if (title.isEmpty() || text.isBlank()) return@mapNotNull null
            Doc(
                title = title,
                text = text,
                source = (obj["source"] as? JsonPrimitive)?.contentOrNull ?: "text",
                enabled = (obj["enabled"] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull() ?: true,
            )
        }
    }
}
