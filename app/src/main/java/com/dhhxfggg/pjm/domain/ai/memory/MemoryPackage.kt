package com.dhhxfggg.pjm.domain.ai.memory

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/**
 * 记忆包的导出 / 导入格式。
 *
 * ### 为什么不能直接复用 MemoryCodec
 * 那条格式是**本机存储**的形状：没有格式标识、没有版本之外的任何元信息。
 * 用户之间互相发一个记忆包时，接收方必须先能回答「这是什么文件」——
 * 拿一份聊天记录喂进去，正确行为是**明确拒绝**，而不是解出一堆空条目
 * 然后把人家的记忆库清空。
 *
 * 所以外面多一层信封：[FORMAT] 是身份，[VERSION] 是兼容线，
 * 里面才是本机那套条目编码（同一套字段，冷库与导出包共用）。
 *
 * ### 导入的合并规则
 * 与 [MemoryStore.merge] 一致：同文本合并（重要度取高、置顶取或），其余追加。
 * 包的条目**不覆盖**本机同 id 的条目 —— 用户自己的记录优先。
 */
object MemoryPackage {
    /** 包的身份标识；改了它等于换一种文件格式 */
    const val FORMAT = "pjm.memory"

    /** 格式版本；读不懂的版本一律拒绝，不猜字段 */
    const val VERSION = 1

    /**
     * 一个记忆包的内容。
     *
     * @property archive 导出时冷库里还有的条目（导入回来后它们仍在冷库，不会自动变热）
     */
    data class Content(
        val book: MemoryBook,
        val archive: List<MemoryEntry> = emptyList(),
        val exportedAt: Long = 0L,
    ) {
        /** 包里一共有多少条（含冷库），界面提示用 */
        val total: Int get() = book.entries.size + archive.size
    }

    fun encode(
        book: MemoryBook,
        archive: List<MemoryEntry> = emptyList(),
        exportedAt: Long = System.currentTimeMillis(),
    ): String =
        buildJsonObject {
            put("format", JsonPrimitive(FORMAT))
            put("version", JsonPrimitive(VERSION))
            put("exportedAt", JsonPrimitive(exportedAt))
            put("profile", JsonPrimitive(book.profile.take(MemoryBook.MAX_PROFILE_CHARS)))
            put("entries", buildJsonArray { book.entries.forEach { add(MemoryCodec.encodeEntry(it)) } })
            put("archive", buildJsonArray { archive.forEach { add(MemoryCodec.encodeEntry(it)) } })
        }.toString()

    /**
     * 解析一个记忆包。
     *
     * @return 解析结果；**不是这个格式**（或版本读不懂）时返回 null，
     *   由调用方明确告诉用户「这不是记忆包」，而不是当成空包导入。
     */
    fun decode(raw: String?): Content? {
        if (raw.isNullOrBlank()) return null
        val root = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return null
        val format = (root["format"] as? JsonPrimitive)?.contentOrNull
        if (format != FORMAT) return null
        val version = (root["version"] as? JsonPrimitive)?.longOrNull ?: return null
        if (version != VERSION.toLong()) return null
        val profile = (root["profile"] as? JsonPrimitive)?.contentOrNull.orEmpty().take(MemoryBook.MAX_PROFILE_CHARS)
        val entries = (root["entries"] as? JsonArray)?.mapNotNull { MemoryCodec.decodeEntry(it) }.orEmpty()
        val archive = (root["archive"] as? JsonArray)?.mapNotNull { MemoryCodec.decodeEntry(it) }.orEmpty()
        val exportedAt = (root["exportedAt"] as? JsonPrimitive)?.longOrNull ?: 0L
        return Content(book = MemoryBook(profile = profile, entries = entries), archive = archive, exportedAt = exportedAt)
    }
}
