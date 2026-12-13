package com.dhhxfggg.pjm.domain.ai.memory

import android.content.Context
import com.dhhxfggg.pjm.domain.util.PjmLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import java.io.File

/**
 * 记忆的冷库：热记忆满了之后被挤出来的条目，**不丢**。
 *
 * ### 为什么必须有
 * 热记忆有 500 条上限（见 [MemoryStore.MAX_ENTRIES]）。超了之后老实现是
 * 直接截断 —— 用户攒了半年的偏好，因为多记了几条就永久消失，而且**毫无提示**。
 * 这是会丢数据的那个问题，不是体验问题。
 *
 * ### 为什么是 JSONL 而不是一个 JSON 数组
 * 追加是 O(1)。写成一个数组的话，每挤出一条就要把整个文件重写一遍；
 * 而挤出的时机恰好是「用户正在聊天」的热路径上。
 * 单行读不出来时也只丢那一行，不影响其余（与 [MemoryCodec] 同一个口径）。
 *
 * ### 冷库不是第二份事实
 * 条目在这里只是**存档**：不参与召回、不计入条数、不进注入。
 * 用户点「恢复」时它们才回到热记忆里。
 */
object MemoryArchive {
    /** 冷库上限：再多就说明用户其实该整理了，但至少不会无限长 */
    const val MAX_ENTRIES = 5_000

    private const val TAG = "MemoryArchive"
    private const val FILE_NAME = "memory_archive.jsonl"

    fun file(context: Context): File = File(context.filesDir, FILE_NAME)

    /**
     * 追加一批被挤出的条目。
     *
     * 整批写一次而不是逐条 append：逐条会产生几十次 open/close，
     * 而这件事发生在「用户刚发完一条消息」的路径上。
     */
    suspend fun append(
        context: Context,
        entries: List<MemoryEntry>,
    ) {
        if (entries.isEmpty()) return
        withContext(Dispatchers.IO) {
            runCatching {
                val file = file(context)
                val lines = entries.map { encodeLine(it) }
                file.appendText(lines.joinToString("\n") + "\n", Charsets.UTF_8)
                trimIfNeeded(file)
            }.onFailure { PjmLogger.w(TAG, "写入冷库失败", it as? Exception) }
        }
    }

    /** 读全部条目（按存入顺序）；读不懂的行跳过 */
    suspend fun read(context: Context): List<MemoryEntry> =
        withContext(Dispatchers.IO) {
            val file = file(context)
            if (!file.isFile) return@withContext emptyList()
            runCatching {
                file
                    .readLines(Charsets.UTF_8)
                    .mapNotNull { decodeLine(it) }
            }.getOrElse {
                PjmLogger.w(TAG, "读取冷库失败", it as? Exception)
                emptyList()
            }
        }

    /** 条数（界面上显示「冷库 N 条」） */
    suspend fun count(context: Context): Int =
        withContext(Dispatchers.IO) {
            val file = file(context)
            if (!file.isFile) return@withContext 0
            runCatching { file.readLines(Charsets.UTF_8).count { it.isNotBlank() } }.getOrDefault(0)
        }

    /**
     * 取出全部并清空。
     *
     * 恢复用：先读出来、再删文件。反过来（先删后读）在读取失败时会**双双丢失**。
     */
    suspend fun drain(context: Context): List<MemoryEntry> =
        withContext(Dispatchers.IO) {
            val entries = read(context)
            if (entries.isNotEmpty()) runCatching { file(context).delete() }
            entries
        }

    suspend fun clear(context: Context) {
        withContext(Dispatchers.IO) {
            runCatching { file(context).delete() }
        }
    }

    /**
     * 一行一个条目。
     *
     * 外面套一层 e 而不是直接把条目平铺在行里：以后要给存档加字段（比如存档时间）
     * 时，新字段不会和条目自己的字段撞名。
     */
    private fun encodeLine(entry: MemoryEntry): String =
        buildJsonObject {
            // 复用记忆条目自己的编码：冷库与记忆的字段必须完全一致，
            // 否则「恢复」回来的条目会丢掉重要度/时间这些属性
            put("e", MemoryCodec.encodeEntry(entry))
        }.toString()

    private fun decodeLine(line: String): MemoryEntry? {
        if (line.isBlank()) return null
        val root = runCatching { Json.parseToJsonElement(line) as? JsonObject }.getOrNull() ?: return null
        val inner = root["e"] ?: return null
        return MemoryCodec.decodeEntry(inner)
    }

    /** 超过上限时只留最新的那部分（重写文件，冷库不是热路径） */
    private fun trimIfNeeded(file: File) {
        val lines = runCatching { file.readLines(Charsets.UTF_8).filter { it.isNotBlank() } }.getOrNull() ?: return
        if (lines.size <= MAX_ENTRIES) return
        val kept = lines.takeLast(MAX_ENTRIES)
        file.writeText(kept.joinToString("\n") + "\n", Charsets.UTF_8)
        PjmLogger.w(TAG, "冷库超过上限，已丢弃最早 " + (lines.size - MAX_ENTRIES) + " 条")
    }
}
