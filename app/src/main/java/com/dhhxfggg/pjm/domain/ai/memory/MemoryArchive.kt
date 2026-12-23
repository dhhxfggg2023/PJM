package com.dhhxfggg.pjm.domain.ai.memory

import android.content.Context
import com.dhhxfggg.pjm.domain.util.DurableFiles
import com.dhhxfggg.pjm.domain.util.PjmLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    private const val TEMP_SUFFIX = ".tmp"

    // 冷库的读、写、恢复共用一把锁：恢复要「读旧文件 → 合并 → 用剩余条目替换」，
    // 中间若有 append 插进来，替换会把新追加的条目一起覆盖掉。
    // 合并本身不会回调 append（MemoryStore.merge(archiveOverflow = false)），
    // 所以持锁跨越 merge 不会死锁。
    private val mutex = Mutex()

    /** 测试注入点：模拟替换阶段掉电/失败；生产保持 null（用 DurableFiles.DefaultFileOps） */
    internal var fileOpsForTest: DurableFiles.FileOps? = null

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
            mutex.withLock {
                runCatching { appendUnlocked(context, entries) }
                    .onFailure { PjmLogger.w(TAG, "写入冷库失败", it as? Exception) }
            }
        }
    }

    /** 读全部条目（按存入顺序）；读不懂的行跳过 */
    suspend fun read(context: Context): List<MemoryEntry> =
        withContext(Dispatchers.IO) {
            mutex.withLock { readUnlocked(context) }
        }

    /** 条数（界面上显示「冷库 N 条」） */
    suspend fun count(context: Context): Int =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val file = fileForRead(context)
                if (!file.isFile) return@withLock 0
                runCatching { file.readLines(Charsets.UTF_8).count { it.isNotBlank() } }.getOrDefault(0)
            }
        }

    /**
     * 确认式恢复：合并成功后才替换冷库文件。
     *
     * ### 为什么不能先删后合并
     * 旧实现先读再删，然后调用方 merge；merge 失败时文件已经没了，
     * 用户看到「已恢复 N 条」，实际整库冷记忆永久消失。
     *
     * 这里把「读 → 合并 → 写回剩余」放在同一个锁里：
     *  - [merge] 抛异常 → 直接退出，旧文件一行不动；
     *  - [merge] 成功 → leftover 是热记忆放不下、需要留在冷库的条目，
     *    用它替换旧文件。merge 若把条目放进了热记忆，旧文件里的副本随之消失；
     *  - 进程在替换前被杀 → 旧文件还在（最多下次重复合并，按文本去重）；
     *  - 进程在替换中被杀 → 临时文件可被下一次读恢复（见 [fileForRead]）。
     *
     * @param merge 把条目并进热记忆，返回仍然放不下、应继续留在冷库的条目
     * @return 实际从冷库取出的条数；冷库为空时返回 0，不会调用 [merge]
     */
    suspend fun restore(
        context: Context,
        merge: suspend (List<MemoryEntry>) -> List<MemoryEntry>,
    ): Int =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val entries = readUnlocked(context)
                if (entries.isEmpty()) return@withLock 0
                val leftover = merge(entries)
                replaceUnlocked(context, leftover)
                entries.size
            }
        }

    suspend fun clear(context: Context) {
        withContext(Dispatchers.IO) {
            mutex.withLock {
                runCatching { file(context).delete() }
                runCatching { tempFile(context).delete() }
            }
        }
    }

    private fun appendUnlocked(
        context: Context,
        entries: List<MemoryEntry>,
    ) {
        val file = fileForRead(context)
        val lines = entries.map { encodeLine(it) }
        file.appendText(lines.joinToString("\n") + "\n", Charsets.UTF_8)
        trimIfNeeded(file)
    }

    private fun readUnlocked(context: Context): List<MemoryEntry> {
        val file = fileForRead(context)
        if (!file.isFile) return emptyList()
        return runCatching {
            file
                .readLines(Charsets.UTF_8)
                .mapNotNull { decodeLine(it) }
        }.getOrElse {
            PjmLogger.w(TAG, "读取冷库失败", it as? Exception)
            emptyList()
        }
    }

    /**
     * 用 [entries] 原子替换冷库内容。
     *
     * 先写临时文件再改名；改名失败时保留临时文件，下一次 [fileForRead] 会尝试恢复它。
     * 失败必须抛出去：调用方不能把「没写成功」报成「已恢复」。
     */
    private fun replaceUnlocked(
        context: Context,
        entries: List<MemoryEntry>,
    ) {
        val text = if (entries.isEmpty()) "" else entries.joinToString("\n") { encodeLine(it) } + "\n"
        val target = file(context)
        // 原子替换：不在 rename 前删除正式文件（rename(2) 原子覆盖已存在的目标）。
        // 旧文件在替换成功前始终完整保留，掉电/异常都不会把冷库变成空档或半截文件。
        DurableFiles.writeAtomically(target, text, fileOpsForTest ?: DurableFiles.DefaultFileOps)
    }

    /** 主文件不在而临时文件在（替换到一半被杀）时，先恢复临时文件 */
    private fun fileForRead(context: Context): File {
        val main = file(context)
        if (main.isFile) return main
        val temp = tempFile(context)
        // 仅在 temp 非空时恢复（replaceUnlocked 允许 leftover 为空时写成合法空文件，这是合法状态）
        if (temp.isFile && (temp.length() > 0L || !main.exists()) && temp.renameTo(main)) return main
        return main
    }

    private fun tempFile(context: Context): File = File(context.filesDir, FILE_NAME + TEMP_SUFFIX)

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
        DurableFiles.writeAtomically(file, kept.joinToString("\n") + "\n", fileOpsForTest ?: DurableFiles.DefaultFileOps)
        PjmLogger.w(TAG, "冷库超过上限，已丢弃最早 " + (lines.size - MAX_ENTRIES) + " 条")
    }
}
