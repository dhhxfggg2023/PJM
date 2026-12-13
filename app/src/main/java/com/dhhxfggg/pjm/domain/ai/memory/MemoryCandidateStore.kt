package com.dhhxfggg.pjm.domain.ai.memory

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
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

private val Context.aiMemoryCandidatesDataStore by contextScopedDataStore(
    name = "ai_memory_candidates",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/**
 * 待确认记忆的队列。
 *
 * ### 它是「记忆库」和「对话」之间的缓冲
 * 对话结束之后，整理器把候选放进这里；只有用户点「采纳」，它才会变成
 * [MemoryEntry]。任何自动写入都是**产品错误**，不是实现细节。
 *
 * ### 为什么进度和候选放在同一个文件
 * 两者一起变：整理器推进了进度，就必须把这一批候选写进去。分开存会在
 * 两次写之间崩溃，留下「这轮已经整理过，但候选没进队列」的永久空洞。
 */
@Singleton
class MemoryCandidateStore
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) {
        private val dataStore get() = context.applicationContext.aiMemoryCandidatesDataStore

        val pending: Flow<List<MemoryCandidate>> =
            dataStore.data.map { prefs -> MemoryCandidateCodec.decode(prefs[KEY]).pending }

        suspend fun load(): MemoryCandidateCodec.Content = MemoryCandidateCodec.decode(dataStore.data.first()[KEY])

        suspend fun cursor(sessionId: String): Long = load().cursors[sessionId] ?: 0L

        /**
         * 放进队列。
         *
         * 去重做两层：同批次内、以及和现有待确认/已忽略的句子比。
         * 与热记忆的比较在调用方（整理器）做 —— 这里拿不到记忆库。
         *
         * @return 实际新增了几条
         */
        suspend fun enqueue(
            sessionId: String,
            drafts: List<MemoryCandidateDraft>,
            now: Long = System.currentTimeMillis(),
        ): Int {
            if (drafts.isEmpty()) return 0
            var added = 0
            dataStore.edit { prefs ->
                val content = MemoryCandidateCodec.decode(prefs[KEY])
                val seen =
                    (content.pending.map { MemoryCandidateParser.normalize(it.text) } + content.rejected)
                        .toMutableSet()
                val fresh =
                    drafts.mapNotNull { draft ->
                        val text = draft.text.trim().take(MemoryCandidate.MAX_TEXT_CHARS)
                        if (text.length < MemoryCandidate.MIN_TEXT_CHARS) return@mapNotNull null
                        if (!seen.add(MemoryCandidateParser.normalize(text))) return@mapNotNull null
                        MemoryCandidate(
                            id = UUID.randomUUID().toString(),
                            text = text,
                            kind = draft.kind,
                            sourceSessionId = sessionId,
                            createdAt = now,
                        )
                    }
                added = fresh.size
                if (fresh.isNotEmpty()) {
                    prefs[KEY] =
                        MemoryCandidateCodec.encode(
                            content.copy(pending = (fresh + content.pending).take(MAX_PENDING)),
                        )
                }
            }
            return added
        }

        /** 推进某个会话的整理进度；只应由整理器在**成功**之后调用 */
        suspend fun advanceCursor(
            sessionId: String,
            messageId: Long,
        ) {
            dataStore.edit { prefs ->
                val content = MemoryCandidateCodec.decode(prefs[KEY])
                val cursors = LinkedHashMap(content.cursors)
                cursors.remove(sessionId)
                cursors[sessionId] = messageId
                while (cursors.size > MAX_CURSOR_SESSIONS) {
                    val oldest = cursors.keys.firstOrNull() ?: break
                    cursors.remove(oldest)
                }
                prefs[KEY] = MemoryCandidateCodec.encode(content.copy(cursors = cursors))
            }
        }

        /** 采纳之后移除 */
        suspend fun remove(id: String) {
            dataStore.edit { prefs ->
                val content = MemoryCandidateCodec.decode(prefs[KEY])
                prefs[KEY] =
                    MemoryCandidateCodec.encode(
                        content.copy(pending = content.pending.filterNot { it.id == id }),
                    )
            }
        }

        /** 忽略：移除，并记住这句话，下一轮不再提 */
        suspend fun reject(id: String) {
            dataStore.edit { prefs ->
                val content = MemoryCandidateCodec.decode(prefs[KEY])
                val candidate = content.pending.firstOrNull { it.id == id } ?: return@edit
                val rejected =
                    (content.rejected + MemoryCandidateParser.normalize(candidate.text))
                        .takeLast(MAX_REJECTED)
                prefs[KEY] =
                    MemoryCandidateCodec.encode(
                        content.copy(
                            pending = content.pending.filterNot { it.id == id },
                            rejected = rejected,
                        ),
                    )
            }
        }

        /** 测试与「清空数据」用；界面不暴露 */
        suspend fun clear() {
            dataStore.edit { prefs -> prefs.remove(KEY) }
        }

        companion object {
            /** 待审上限：没人处理时会一直堆，30 条已远超一次整理的量 */
            const val MAX_PENDING = 30

            /** 记住多少条被忽略的句子 */
            const val MAX_REJECTED = 200

            /** 记住多少个会话的整理进度 */
            const val MAX_CURSOR_SESSIONS = 200

            private val KEY = stringPreferencesKey("candidates")
        }
    }
