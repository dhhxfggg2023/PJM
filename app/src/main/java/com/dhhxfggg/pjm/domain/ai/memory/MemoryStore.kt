package com.dhhxfggg.pjm.domain.ai.memory

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.dhhxfggg.pjm.domain.util.contextScopedDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 长期记忆的总开关与分项开关。
 *
 * ### 主开关默认关
 * 默认就是普通聊天：不注入、不读写记忆、不起任何后台任务。
 * 用户打开之后才需要为「它为什么记得这些」负责。
 *
 * @property masterEnabled 总开关（默认关）
 * @property memoryEnabled 记忆注入（总开关打开后生效）
 * @property knowledgeEnabled 知识库检索（总开关打开后生效）
 */
data class AiMemorySettings(
    val masterEnabled: Boolean = false,
    val memoryEnabled: Boolean = true,
    val knowledgeEnabled: Boolean = true,
)

private val Context.aiMemoryDataStore by contextScopedDataStore(
    name = "ai_memory",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/**
 * 长期记忆的存储。
 *
 * 整本记忆序列化成一条 JSON 存 DataStore：条目之间没有外键关系，
 * 一次写天然原子；不做 Room 表也就不需要迁移。
 *
 * ### 为什么所有写操作都在 `edit {}` 里读最新值
 * 界面拿到的 `_state` 可能已经过期。用「读 → 改 → 写」在同一事务里完成，
 * 避免两次点击互相覆盖（人格存储踩过同样的坑）。
 */
@Singleton
class MemoryStore
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) {
        private val dataStore get() = context.applicationContext.aiMemoryDataStore

        val settings: Flow<AiMemorySettings> =
            dataStore.data.map { prefs ->
                AiMemorySettings(
                    masterEnabled = prefs[KEY_MASTER] ?: false,
                    memoryEnabled = prefs[KEY_MEMORY] ?: true,
                    knowledgeEnabled = prefs[KEY_KNOWLEDGE] ?: true,
                )
            }

        val book: Flow<MemoryBook> = dataStore.data.map { prefs -> MemoryCodec.decode(prefs[KEY_BOOK]) }

        suspend fun loadSettings(): AiMemorySettings = settings.first()

        suspend fun load(): MemoryBook = book.first()

        suspend fun saveSettings(settings: AiMemorySettings) {
            dataStore.edit { prefs ->
                prefs[KEY_MASTER] = settings.masterEnabled
                prefs[KEY_MEMORY] = settings.memoryEnabled
                prefs[KEY_KNOWLEDGE] = settings.knowledgeEnabled
            }
        }

        /** 新增一条记忆；返回落库后的条目（界面直接用它更新列表） */
        suspend fun addEntry(
            text: String,
            importance: Int = 3,
            now: Long = System.currentTimeMillis(),
        ): MemoryEntry? {
            val trimmed = text.trim().take(MemoryEntry.MAX_TEXT_CHARS)
            if (trimmed.isEmpty()) return null
            var created: MemoryEntry? = null
            var dropped: List<MemoryEntry> = emptyList()
            dataStore.edit { prefs ->
                val book = MemoryCodec.decode(prefs[KEY_BOOK])
                val entry =
                    MemoryEntry(
                        id = UUID.randomUUID().toString(),
                        text = trimmed,
                        importance = importance.coerceIn(MemoryEntry.IMPORTANCE_RANGE),
                        createdAt = now,
                    )
                val (entries, overflow) = trimToCap(listOf(entry) + book.entries)
                dropped = overflow
                prefs[KEY_BOOK] = MemoryCodec.encode(book.copy(entries = entries))
                // 新条目若自己就被挤出热库（低重要度撞上满库），它已进冷库，不再作为「已保存到热库」返回；
                // 否则调用方会以为它在热库里、列表里却找不到。
                created = entry.takeIf { e -> entries.any { it.id == e.id } }
            }
            // 满出来的进冷库，不丢。放在 edit{} 之外：DataStore 的写事务里不做文件 IO
            MemoryArchive.append(context, dropped)
            return created
        }

        /**
         * 与 [addEntry] 相同，但同一句话已经在库里时**不重复添加**。
         *
         * 候选采纳走这条路：用户可能先手动记了同一句话，或者两个会话
         * 整理出了同一条。手动「添加一条记忆」仍走 [addEntry] ——
         * 用户明确要加两遍是他的自由，自动流程不该替他做这个决定。
         *
         * @return 新增的条目；已存在时返回 null
         */
        suspend fun addUnique(
            text: String,
            importance: Int = 3,
            now: Long = System.currentTimeMillis(),
        ): MemoryEntry? {
            val trimmed = text.trim().take(MemoryEntry.MAX_TEXT_CHARS)
            if (trimmed.isEmpty()) return null
            val key = MemoryCandidateParser.normalize(trimmed)
            var created: MemoryEntry? = null
            var dropped: List<MemoryEntry> = emptyList()
            dataStore.edit { prefs ->
                val book = MemoryCodec.decode(prefs[KEY_BOOK])
                if (book.entries.any { MemoryCandidateParser.normalize(it.text) == key }) return@edit
                val entry =
                    MemoryEntry(
                        id = UUID.randomUUID().toString(),
                        text = trimmed,
                        importance = importance.coerceIn(MemoryEntry.IMPORTANCE_RANGE),
                        createdAt = now,
                    )
                val (entries, overflow) = trimToCap(listOf(entry) + book.entries)
                dropped = overflow
                prefs[KEY_BOOK] = MemoryCodec.encode(book.copy(entries = entries))
                created = entry.takeIf { e -> entries.any { it.id == e.id } }
            }
            MemoryArchive.append(context, dropped)
            return created
        }

        suspend fun deleteEntry(id: String) = deleteEntries(setOf(id))

        /**
         * 一次删除多条记忆。
         *
         * 选择模式可能一次勾几百条；逐条 deleteEntry 会做几百次 DataStore
         * 读改写，既慢又可能在两次写之间被别的操作插队。这里在一次 edit
         * 事务里过滤掉全部目标 id。
         */
        suspend fun deleteEntries(ids: Collection<String>) {
            if (ids.isEmpty()) return
            val targets = ids.toSet()
            dataStore.edit { prefs ->
                val book = MemoryCodec.decode(prefs[KEY_BOOK])
                prefs[KEY_BOOK] = MemoryCodec.encode(book.copy(entries = book.entries.filterNot { it.id in targets }))
            }
        }

        suspend fun setPinned(
            id: String,
            pinned: Boolean,
        ) {
            dataStore.edit { prefs ->
                val book = MemoryCodec.decode(prefs[KEY_BOOK])
                val entries =
                    book.entries.map { entry ->
                        if (entry.id == id) entry.copy(pinned = pinned, importance = if (pinned) 5 else entry.importance) else entry
                    }
                prefs[KEY_BOOK] = MemoryCodec.encode(book.copy(entries = entries))
            }
        }

        suspend fun updateProfile(profile: String) {
            dataStore.edit { prefs ->
                val book = MemoryCodec.decode(prefs[KEY_BOOK])
                prefs[KEY_BOOK] = MemoryCodec.encode(book.copy(profile = profile.take(MemoryBook.MAX_PROFILE_CHARS)))
            }
        }

        /** 召回后记一次使用：越常用的记忆越牢（复述效应） */
        suspend fun recordUsage(
            ids: List<String>,
            now: Long = System.currentTimeMillis(),
        ) {
            if (ids.isEmpty()) return
            dataStore.edit { prefs ->
                val book = MemoryCodec.decode(prefs[KEY_BOOK])
                val used = ids.toSet()
                val entries =
                    book.entries.map { entry ->
                        if (entry.id in used) entry.copy(lastUsedAt = now, useCount = entry.useCount + 1) else entry
                    }
                prefs[KEY_BOOK] = MemoryCodec.encode(book.copy(entries = entries))
            }
        }

        /**
         * 合并导入：同 id 取新，其余按文本去重后追加。
         *
         * @param archiveOverflow 超过热记忆上限时是否自动把挤出的条目写进冷库。
         *   冷库恢复时必须传 false：恢复的正是冷库里的条目，自动写回会把
         *   「merge 成功后才删旧冷库」的原子性又破坏掉。返回值就是这些挤出的条目，
         *   由调用方决定写到哪。
         * @return 被挤出热记忆、没有写进冷库的条目
         */
        suspend fun merge(
            imported: MemoryBook,
            archiveOverflow: Boolean = true,
        ): List<MemoryEntry> {
            var dropped: List<MemoryEntry> = emptyList()
            dataStore.edit { prefs ->
                val local = MemoryCodec.decode(prefs[KEY_BOOK])
                // 用 LinkedHashMap 保持确定性顺序：trimToCap 在同分时按输入顺序取舍，
                // HashMap 的迭代顺序不确定，会让「哪些条目被挤进冷库」随每次运行漂移。
                val merged = LinkedHashMap<String, MemoryEntry>()
                local.entries.forEach { merged[it.text.trim()] = it }
                imported.entries.forEach { entry ->
                    val key = entry.text.trim()
                    val existing = merged[key]
                    merged[key] =
                        if (existing == null) {
                            entry
                        } else if (existing.id == entry.id) {
                            // 同 id：取较新的一份（createdAt 更新者），保留本地置顶状态。
                            val newer = if (entry.createdAt >= existing.createdAt) entry else existing
                            newer.copy(pinned = existing.pinned || entry.pinned)
                        } else {
                            existing.copy(
                                importance = maxOf(existing.importance, entry.importance),
                                pinned = existing.pinned || entry.pinned,
                                useCount = existing.useCount + entry.useCount,
                                lastUsedAt = maxOf(existing.lastUsedAt, entry.lastUsedAt),
                            )
                        }
                }
                val profile = if (local.profile.isBlank()) imported.profile else local.profile
                val (kept, overflow) = trimToCap(merged.values.toList())
                dropped = overflow
                prefs[KEY_BOOK] = MemoryCodec.encode(MemoryBook(profile = profile, entries = kept))
            }
            if (archiveOverflow) MemoryArchive.append(context, dropped)
            return dropped
        }

        /**
         * 上限 500 条：置顶与高重要度优先保留，其余按新到旧。
         *
         * @return 保留的条目 + **被挤出去**的条目。挤出去的由调用方送进
         *   [MemoryArchive]，而不是直接丢掉 —— 旧实现在这里 take 完就扔，
         *   用户攒的记忆会在毫无提示的情况下消失。
         */
        private fun trimToCap(entries: List<MemoryEntry>): Pair<List<MemoryEntry>, List<MemoryEntry>> {
            if (entries.size <= MAX_ENTRIES) return entries to emptyList()
            val sorted =
                entries.sortedWith(
                    compareByDescending<MemoryEntry> { it.pinned }
                        .thenByDescending { it.importance }
                        .thenByDescending { it.createdAt },
                )
            return sorted.take(MAX_ENTRIES) to sorted.drop(MAX_ENTRIES)
        }

        companion object {
            /** 热记忆上限；超过后低分条目应进冷库（v1 先直接截断） */
            const val MAX_ENTRIES = 500

            private val KEY_MASTER = booleanPreferencesKey("master_enabled")
            private val KEY_MEMORY = booleanPreferencesKey("memory_enabled")
            private val KEY_KNOWLEDGE = booleanPreferencesKey("knowledge_enabled")
            private val KEY_BOOK = stringPreferencesKey("memory_book")
        }
    }
