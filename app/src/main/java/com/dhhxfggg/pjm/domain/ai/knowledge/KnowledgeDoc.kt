package com.dhhxfggg.pjm.domain.ai.knowledge

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject

/**
 * 知识库里的一个文档（元数据）。
 *
 * 原文存在应用私有目录的纯文本文件里，这里只记"有哪些、叫什么、多大"。
 * 索引（切块）是**可重建的派生数据**，不落库 —— 删掉索引重建即可，
 * 真丢了要命的是原文。
 */
data class KnowledgeDoc(
    val id: String,
    val title: String,
    val source: String = "text",
    val charCount: Int = 0,
    val chunkCount: Int = 0,
    val createdAt: Long = 0L,
    val enabled: Boolean = true,
    /** 原文超过单份上限、只收进了前一部分（界面上要标出来，别让人以为整本都在这儿） */
    val truncated: Boolean = false,
)

/** 一条检索命中 */
data class KnowledgeHit(
    val docId: String,
    val title: String,
    val text: String,
    val score: Double,
)

/**
 * 一份资料里的一个原文块，带出处。
 *
 * 向量索引需要「文本 + 标题」：命中后要能告诉模型这段话出自哪里，
 * 而只存字符串会把出处丢掉。
 */
data class KnowledgeChunk(
    val docId: String,
    val title: String,
    val order: Int,
    val text: String,
)

object KnowledgeCodec {
    const val VERSION = 1

    private val json = Json { ignoreUnknownKeys = true }

    fun encode(docs: List<KnowledgeDoc>): String =
        buildJsonObject {
            put("version", JsonPrimitive(VERSION))
            put(
                "docs",
                buildJsonArray {
                    docs.forEach { doc ->
                        add(
                            buildJsonObject {
                                put("id", JsonPrimitive(doc.id))
                                put("title", JsonPrimitive(doc.title))
                                put("source", JsonPrimitive(doc.source))
                                put("charCount", JsonPrimitive(doc.charCount))
                                put("chunkCount", JsonPrimitive(doc.chunkCount))
                                put("createdAt", JsonPrimitive(doc.createdAt))
                                put("enabled", JsonPrimitive(doc.enabled))
                                put("truncated", JsonPrimitive(doc.truncated))
                            },
                        )
                    }
                },
            )
        }.toString()

    fun decode(raw: String?): List<KnowledgeDoc> {
        if (raw.isNullOrBlank()) return emptyList()
        val root = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return emptyList()
        val version = (root["version"] as? JsonPrimitive)?.content?.toIntOrNull() ?: VERSION
        if (version != VERSION) return emptyList()
        return (root["docs"] as? JsonArray)
            ?.mapNotNull { element ->
                val obj = element as? JsonObject ?: return@mapNotNull null
                val id = (obj["id"] as? JsonPrimitive)?.content ?: return@mapNotNull null
                val title = (obj["title"] as? JsonPrimitive)?.content?.trim().orEmpty()
                if (id.isBlank() || title.isEmpty()) return@mapNotNull null
                KnowledgeDoc(
                    id = id,
                    title = title,
                    source = (obj["source"] as? JsonPrimitive)?.content ?: "text",
                    charCount = (obj["charCount"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0,
                    chunkCount = (obj["chunkCount"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0,
                    createdAt = (obj["createdAt"] as? JsonPrimitive)?.content?.toLongOrNull() ?: 0L,
                    enabled = (obj["enabled"] as? JsonPrimitive)?.content?.toBooleanStrictOrNull() ?: true,
                    // 老数据没有这个字段：缺省 false，与「没截断过」一致
                    truncated = (obj["truncated"] as? JsonPrimitive)?.content?.toBooleanStrictOrNull() ?: false,
                )
            }.orEmpty()
    }
}

/**
 * 把长文切成检索块。
 *
 * 按**空行分段**合并到目标长度，块间留一点重叠，避免一句话被切断后两边都查不到。
 * 500 字大约是模型一次能读进去、又足够自洽的最小单位。
 */
object KnowledgeChunker {
    const val TARGET_CHARS = 500
    const val OVERLAP_CHARS = 60

    fun split(text: String): List<String> {
        val normalized = text.replace("\r\n", "\n").replace('\r', '\n').trim()
        if (normalized.isEmpty()) return emptyList()
        val paragraphs =
            normalized
                .split(Regex("\n\\s*\n"))
                .map { it.trim() }
                .filter { it.isNotEmpty() }
        if (paragraphs.isEmpty()) return emptyList()

        val chunks = mutableListOf<String>()
        val current = StringBuilder()
        var overlap = ""

        fun flush() {
            val body = current.toString().trim()
            if (body.isNotEmpty()) {
                chunks.add(body)
                overlap = body.takeLast(OVERLAP_CHARS)
            }
            current.setLength(0)
        }

        paragraphs.forEach { paragraph ->
            val segments = if (paragraph.length > TARGET_CHARS * 2) paragraph.chunked(TARGET_CHARS) else listOf(paragraph)
            segments.forEach { segment ->
                if (current.isNotEmpty() && current.length + segment.length + 1 > TARGET_CHARS) {
                    flush()
                    if (overlap.isNotEmpty()) current.append(overlap).append('\n')
                }
                current.append(segment).append('\n')
            }
        }
        flush()
        return chunks
    }
}
