package com.dhhxfggg.pjm.domain.ai.memory

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject

/**
 * 一条长期记忆。
 *
 * @property text 一句话事实，硬上限 [MAX_TEXT_CHARS] 字 —— 记忆是索引不是原文，
 *   超过这个长度说明它在抄原文，检索和注入都会变贵。
 * @property importance 1..5；用户置顶时按 5 处理
 * @property pinned 用户置顶：永不衰减，召回时加权
 * @property lastUsedAt 上次被召回的毫秒时间戳；[useCount] 越大越"牢"
 */
data class MemoryEntry(
    val id: String,
    val text: String,
    val importance: Int = 3,
    val pinned: Boolean = false,
    val createdAt: Long = 0L,
    val lastUsedAt: Long = 0L,
    val useCount: Int = 0,
) {
    companion object {
        /** 单条记忆的硬上限 */
        const val MAX_TEXT_CHARS = 160

        /** 用户能选的重要度范围 */
        val IMPORTANCE_RANGE = 1..5
    }
}

/** 用户画像 + 全部记忆；一次整体读写，避免「画像改了但条目没改」的中间态 */
data class MemoryBook(
    val profile: String = "",
    val entries: List<MemoryEntry> = emptyList(),
) {
    companion object {
        /** 画像同样按一句话处理 */
        const val MAX_PROFILE_CHARS = 200

        val EMPTY = MemoryBook()
    }
}

/**
 * 记忆的 JSON 编解码。
 *
 * 规则与 [com.dhhxfggg.pjm.domain.ai.AiPersonaCodec] 一致：
 * 单条坏掉跳过它，整段读不懂就回空库 —— **不能因为一条脏数据让用户丢掉全部记忆**。
 */
object MemoryCodec {
    const val VERSION = 1

    private val json = Json { ignoreUnknownKeys = true }

    fun encode(book: MemoryBook): String =
        buildJsonObject {
            put("version", JsonPrimitive(VERSION))
            put("profile", JsonPrimitive(book.profile.take(MemoryBook.MAX_PROFILE_CHARS)))
            put(
                "entries",
                buildJsonArray {
                    book.entries.forEach { entry ->
                        add(
                            buildJsonObject {
                                put("id", JsonPrimitive(entry.id))
                                put("text", JsonPrimitive(entry.text.take(MemoryEntry.MAX_TEXT_CHARS)))
                                put("importance", JsonPrimitive(entry.importance.coerceIn(MemoryEntry.IMPORTANCE_RANGE)))
                                put("pinned", JsonPrimitive(entry.pinned))
                                put("createdAt", JsonPrimitive(entry.createdAt))
                                put("lastUsedAt", JsonPrimitive(entry.lastUsedAt))
                                put("useCount", JsonPrimitive(entry.useCount))
                            },
                        )
                    }
                },
            )
        }.toString()

    fun decode(raw: String?): MemoryBook {
        if (raw.isNullOrBlank()) return MemoryBook.EMPTY
        val root = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return MemoryBook.EMPTY
        val version = (root["version"] as? JsonPrimitive)?.content?.toIntOrNull() ?: VERSION
        // 未来版本：读不懂就回空库，不猜字段
        if (version != VERSION) return MemoryBook.EMPTY
        val profile = (root["profile"] as? JsonPrimitive)?.content.orEmpty().take(MemoryBook.MAX_PROFILE_CHARS)
        val entries =
            (root["entries"] as? JsonArray)
                ?.mapNotNull { decodeEntry(it) }
                .orEmpty()
        return MemoryBook(profile = profile, entries = entries)
    }

    /** 单条坏掉返回 null（跳过它，保住其余的） */
    private fun decodeEntry(element: JsonElement): MemoryEntry? {
        val obj = element as? JsonObject ?: return null
        val id = obj.str("id")?.takeIf { it.isNotBlank() } ?: return null
        val text = obj.str("text")?.trim().orEmpty()
        if (text.isEmpty()) return null
        return MemoryEntry(
            id = id,
            text = text.take(MemoryEntry.MAX_TEXT_CHARS),
            importance = (obj.str("importance")?.toIntOrNull() ?: 3).coerceIn(MemoryEntry.IMPORTANCE_RANGE),
            pinned = obj.str("pinned")?.toBooleanStrictOrNull() ?: false,
            createdAt = obj.str("createdAt")?.toLongOrNull() ?: 0L,
            lastUsedAt = obj.str("lastUsedAt")?.toLongOrNull() ?: 0L,
            useCount = obj.str("useCount")?.toIntOrNull() ?: 0,
        )
    }

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.content
}
