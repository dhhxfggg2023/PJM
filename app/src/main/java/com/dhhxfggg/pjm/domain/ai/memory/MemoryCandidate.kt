package com.dhhxfggg.pjm.domain.ai.memory

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject

/**
 * 从对话里整理出来、还没有被用户确认的一条记忆。
 *
 * ### 为什么先放着，不直接写进记忆库
 * 模型提取的东西会有幻觉、会把客套话当事实、会把一次性的任务记得很牢。
 * 直接写进记忆库，用户要花更多力气去删；而候选队列的成本只是「看一眼」。
 * 这条产品规则是用户定的：默认进待审列表。
 *
 * @property kind [Kind.FACT] 是用户明说过的事实/偏好；[Kind.REFLECTION] 是
 *   从多轮发言里看出的较长期状态（提示词要求「有多处依据」，但仍然是推断）
 * @property sourceSessionId 从哪个会话整理出来的；只用于展示与排查
 */
data class MemoryCandidate(
    val id: String,
    val text: String,
    val kind: Kind = Kind.FACT,
    val importance: Int = 3,
    val sourceSessionId: String = "",
    val createdAt: Long = 0L,
) {
    enum class Kind {
        FACT,
        REFLECTION,
        ;

        val key: String
            get() = if (this == REFLECTION) "reflection" else "fact"

        companion object {
            fun from(raw: String?): Kind = if (raw == "reflection") REFLECTION else FACT
        }
    }

    companion object {
        /** 太短的句子多半是「好的」「是的」，不是记忆 */
        const val MIN_TEXT_CHARS = 6

        /** 与 [MemoryEntry.MAX_TEXT_CHARS] 一致：候选最终就是一条记忆 */
        const val MAX_TEXT_CHARS = MemoryEntry.MAX_TEXT_CHARS
    }
}

/** 解析后、尚未分配 id 的候选 */
data class MemoryCandidateDraft(
    val text: String,
    val kind: MemoryCandidate.Kind,
)

/**
 * 解析整理模型的输出。
 *
 * ### 为什么是逐行前缀，而不是 JSON
 * 弱模型在 JSON 上最常见的失败是少一个引号、多一段解释 —— 整段解析失败，
 * 于是一次整理白花钱。逐行格式坏一行只丢一行，而且模型更容易照做。
 *
 * ### 为什么允许没有前缀
 * 有些模型会把格式说明当建议，直接输出「用户喜欢…」。全都丢掉的话，
 * 用户会以为功能没生效。所以：**只要出现了任何前缀，就只认前缀行**；
 * 一个前缀都没有时，才把像句子的行按事实收下。
 */
object MemoryCandidateParser {
    private val PREFIX =
        Regex(
            "^\\s*(FACT|NOTE|OBS|REFLECT|事实|观察|反思)\\s*[:：]\\s*(.*)$",
            RegexOption.IGNORE_CASE,
        )
    private val BULLET = Regex("^\\s*(?:[-*•]|\\d+[.)、])\\s*")
    private val NONE = setOf("NONE", "NONE.", "无", "没有", "没有可提取的内容")

    fun parse(raw: String): List<MemoryCandidateDraft> {
        val prefixed = mutableListOf<MemoryCandidateDraft>()
        val plain = mutableListOf<MemoryCandidateDraft>()
        raw
            .replace("\r", "")
            .split('\n')
            .forEach { rawLine ->
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith("```")) return@forEach
                if (line.uppercase() in NONE) return@forEach
                val body = line.replace(BULLET, "").trim()
                val match = PREFIX.find(body)
                if (match != null) {
                    val kind =
                        when (match.groupValues[1].uppercase()) {
                            "NOTE", "OBS", "REFLECT", "观察", "反思" -> MemoryCandidate.Kind.REFLECTION
                            else -> MemoryCandidate.Kind.FACT
                        }
                    clean(match.groupValues[2])?.let { prefixed.add(MemoryCandidateDraft(it, kind)) }
                    return@forEach
                }
                // 标题、说明句：以冒号结尾或带 markdown 标记的都不像记忆
                if (body.endsWith(":") || body.endsWith("：") || body.startsWith("#")) return@forEach
                clean(body)?.let { plain.add(MemoryCandidateDraft(it, MemoryCandidate.Kind.FACT)) }
            }
        val picked = if (prefixed.isNotEmpty()) prefixed else plain
        val seen = mutableSetOf<String>()
        return picked
            .filter { draft -> seen.add(normalize(draft.text)) }
            .take(MAX_CANDIDATES)
    }

    /** 去掉模型爱加的引号与空白；不合格返回 null */
    private fun clean(raw: String): String? {
        val text =
            raw
                .trim()
                .trim('"', '「', '」', '“', '”', '\'', '`')
                .trim()
                .replace(Regex("\\s+"), " ")
        if (text.length < MemoryCandidate.MIN_TEXT_CHARS) return null
        return text.take(MemoryCandidate.MAX_TEXT_CHARS)
    }

    /** 去重用的归一化：大小写与连续空白不区分 */
    fun normalize(text: String): String = text.trim().replace(Regex("\\s+"), " ").lowercase()

    /** 一次最多收几条；再多会把待审列表变成第二份聊天记录 */
    const val MAX_CANDIDATES = 3
}

/**
 * 候选队列的持久化。
 *
 * 一个 JSON 里放三样东西：待确认条目、每个会话的整理进度、被忽略过的句子。
 * 三者一起读写，避免「进度前进了但候选没写进去」这种丢条目的中间态。
 *
 * ### 为什么要记「忽略过的句子」
 * 不记的话，下一轮整理会把同一句话再提一次。用户已经明确说过「不」，
 * 再问一遍不是尊重，是骚扰。
 */
object MemoryCandidateCodec {
    const val VERSION = 1

    private val json = Json { ignoreUnknownKeys = true }

    /** 解码结果：三个部分缺一不可，但都可以为空 */
    data class Content(
        val pending: List<MemoryCandidate> = emptyList(),
        val cursors: Map<String, Long> = emptyMap(),
        val rejected: List<String> = emptyList(),
    )

    fun encode(content: Content): String =
        buildJsonObject {
            put("version", JsonPrimitive(VERSION))
            put(
                "pending",
                buildJsonArray {
                    content.pending.forEach { candidate ->
                        add(
                            buildJsonObject {
                                put("id", JsonPrimitive(candidate.id))
                                put("text", JsonPrimitive(candidate.text.take(MemoryCandidate.MAX_TEXT_CHARS)))
                                put("kind", JsonPrimitive(candidate.kind.key))
                                put("importance", JsonPrimitive(candidate.importance))
                                put("sourceSessionId", JsonPrimitive(candidate.sourceSessionId))
                                put("createdAt", JsonPrimitive(candidate.createdAt))
                            },
                        )
                    }
                },
            )
            put(
                "cursors",
                buildJsonObject {
                    content.cursors.forEach { (sessionId, messageId) ->
                        put(sessionId, JsonPrimitive(messageId))
                    }
                },
            )
            put(
                "rejected",
                buildJsonArray {
                    content.rejected.forEach { add(JsonPrimitive(it)) }
                },
            )
        }.toString()

    fun decode(raw: String?): Content {
        if (raw.isNullOrBlank()) return Content()
        val root = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return Content()
        val version = (root["version"] as? JsonPrimitive)?.content?.toIntOrNull() ?: VERSION
        if (version != VERSION) return Content()
        val pending =
            (root["pending"] as? JsonArray)
                ?.mapNotNull { element -> decodeCandidate(element) }
                .orEmpty()
        val cursors =
            (root["cursors"] as? JsonObject)
                ?.mapNotNull { (key, value) ->
                    val id = (value as? JsonPrimitive)?.content?.toLongOrNull() ?: return@mapNotNull null
                    key to id
                }?.toMap()
                .orEmpty()
        val rejected =
            (root["rejected"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.content?.takeIf(String::isNotBlank) }
                .orEmpty()
        return Content(pending = pending, cursors = cursors, rejected = rejected)
    }

    private fun decodeCandidate(element: kotlinx.serialization.json.JsonElement): MemoryCandidate? {
        val obj = element as? JsonObject ?: return null
        val id = (obj["id"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() } ?: return null
        val rawText = (obj["text"] as? JsonPrimitive)?.content
        val text =
            rawText
                ?.trim()
                ?.take(MemoryCandidate.MAX_TEXT_CHARS)
                ?.takeIf { it.length >= MemoryCandidate.MIN_TEXT_CHARS }
                ?: return null
        return MemoryCandidate(
            id = id,
            text = text,
            kind = MemoryCandidate.Kind.from((obj["kind"] as? JsonPrimitive)?.content),
            importance =
                ((obj["importance"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 3)
                    .coerceIn(MemoryEntry.IMPORTANCE_RANGE),
            sourceSessionId = (obj["sourceSessionId"] as? JsonPrimitive)?.content.orEmpty(),
            createdAt = (obj["createdAt"] as? JsonPrimitive)?.content?.toLongOrNull() ?: 0L,
        )
    }
}
