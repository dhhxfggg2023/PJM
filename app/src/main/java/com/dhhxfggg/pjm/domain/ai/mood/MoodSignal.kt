package com.dhhxfggg.pjm.domain.ai.mood

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.dhhxfggg.pjm.domain.ai.ContextManager
import com.dhhxfggg.pjm.domain.util.contextScopedDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 用户为「此刻」给对话加的一条语气提示。
 *
 * ### 它不是情绪识别
 * 这里不推断用户的心情，也不声称模型有情绪。它只是用户自己写下的一句话
 * （「想被安慰」「只要结论」），由 [MoodPrompt] 交给模型当语气参考。
 * 把「AI 察觉到你在难过」写进产品，等于替用户编造一个它无法验证的判断。
 *
 * ### 为什么有有效期
 * 状态是临时的。昨天标记的「今天很累」如果明天还生效，模型会一直用错语气，
 * 而用户早就忘了自己标过。12 小时后自动失效，不需要用户回来清理。
 *
 * @property text 一句话，最长 [MAX_TEXT_CHARS]
 * @property createdAt 毫秒时间戳；超过 [TTL_MS] 即失效
 */
data class MoodSignal(
    val id: String,
    val text: String,
    val createdAt: Long,
) {
    fun isActive(now: Long): Boolean {
        val age = now - createdAt
        return age in 0 until TTL_MS
    }

    companion object {
        const val MAX_TEXT_CHARS = 60

        /** 同时生效的上限；再多会变成一长串指令，模型只会记住最后一句 */
        const val MAX_SIGNALS = 3

        /** 12 小时 */
        const val TTL_MS = 12L * 60 * 60 * 1000
    }
}

/**
 * 状态标记的存储。
 *
 * 全局一份，不按会话分：用户说「我现在很累」是在说自己，不是在说某个对话。
 * 按会话存会让同一个状态在切会话时消失，而用户没有理由再标一次。
 *
 * 写操作全部在 `edit {}` 里读最新值，理由与人格、记忆存储相同：
 * 界面持有的快照可能已经过期。
 */
@Singleton
class MoodSignalStore
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) {
        private val dataStore get() = context.applicationContext.aiMoodDataStore

        val signals: Flow<List<MoodSignal>> =
            dataStore.data.map { prefs -> MoodCodec.decode(prefs[KEY_SIGNALS]) }

        suspend fun load(): List<MoodSignal> = signals.first()

        /** 当前仍有效的几条（按加入顺序，最新在前） */
        suspend fun active(now: Long = System.currentTimeMillis()): List<MoodSignal> = load().filter { it.isActive(now) }.take(MoodSignal.MAX_SIGNALS)

        /**
         * 点一下预置项：已经有同一句就移除，没有就加上。
         *
         * @return 写入后的全部条目（调用方一般不需要，流会自己更新）
         */
        suspend fun toggle(
            text: String,
            now: Long = System.currentTimeMillis(),
        ): List<MoodSignal> {
            val trimmed = text.trim().take(MoodSignal.MAX_TEXT_CHARS)
            if (trimmed.isEmpty()) return load()
            var result: List<MoodSignal> = emptyList()
            dataStore.edit { prefs ->
                val current = MoodCodec.decode(prefs[KEY_SIGNALS]).filter { it.isActive(now) }
                val existing = current.firstOrNull { it.text == trimmed }
                val next =
                    if (existing != null) {
                        current.filterNot { it.id == existing.id }
                    } else {
                        (listOf(MoodSignal(UUID.randomUUID().toString(), trimmed, now)) + current)
                            .take(MoodSignal.MAX_SIGNALS)
                    }
                result = next
                prefs[KEY_SIGNALS] = MoodCodec.encode(next)
            }
            return result
        }

        /** 新增一条；同一句话已经存在时不重复加（也不删掉） */
        suspend fun add(
            text: String,
            now: Long = System.currentTimeMillis(),
        ): List<MoodSignal> {
            val trimmed = text.trim().take(MoodSignal.MAX_TEXT_CHARS)
            if (trimmed.isEmpty()) return load()
            var result: List<MoodSignal> = emptyList()
            dataStore.edit { prefs ->
                val current = MoodCodec.decode(prefs[KEY_SIGNALS]).filter { it.isActive(now) }
                val next =
                    if (current.any { it.text == trimmed }) {
                        current
                    } else {
                        (listOf(MoodSignal(UUID.randomUUID().toString(), trimmed, now)) + current)
                            .take(MoodSignal.MAX_SIGNALS)
                    }
                result = next
                prefs[KEY_SIGNALS] = MoodCodec.encode(next)
            }
            return result
        }

        suspend fun remove(id: String) {
            dataStore.edit { prefs ->
                val next = MoodCodec.decode(prefs[KEY_SIGNALS]).filterNot { it.id == id }
                prefs[KEY_SIGNALS] = MoodCodec.encode(next)
            }
        }

        suspend fun clear() {
            dataStore.edit { prefs -> prefs[KEY_SIGNALS] = MoodCodec.encode(emptyList()) }
        }

        private companion object {
            val KEY_SIGNALS = stringPreferencesKey("mood_signals")
        }
    }

private val Context.aiMoodDataStore by contextScopedDataStore(
    name = "ai_mood",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/** 状态标记的 JSON 编解码；单条坏掉跳过，不因一条脏数据丢掉全部 */
object MoodCodec {
    const val VERSION = 1

    private val json = Json { ignoreUnknownKeys = true }

    fun encode(signals: List<MoodSignal>): String =
        buildJsonObject {
            put("version", JsonPrimitive(VERSION))
            put(
                "signals",
                buildJsonArray {
                    signals.forEach { signal ->
                        add(
                            buildJsonObject {
                                put("id", JsonPrimitive(signal.id))
                                put("text", JsonPrimitive(signal.text.take(MoodSignal.MAX_TEXT_CHARS)))
                                put("createdAt", JsonPrimitive(signal.createdAt))
                            },
                        )
                    }
                },
            )
        }.toString()

    fun decode(raw: String?): List<MoodSignal> {
        if (raw.isNullOrBlank()) return emptyList()
        val root = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return emptyList()
        val version = (root["version"] as? JsonPrimitive)?.content?.toIntOrNull() ?: VERSION
        if (version != VERSION) return emptyList()
        return (root["signals"] as? JsonArray)
            ?.mapNotNull { element ->
                val obj = element as? JsonObject ?: return@mapNotNull null
                val id = obj.str("id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val text =
                    obj
                        .str("text")
                        ?.trim()
                        .orEmpty()
                        .take(MoodSignal.MAX_TEXT_CHARS)
                if (text.isEmpty()) return@mapNotNull null
                MoodSignal(
                    id = id,
                    text = text,
                    createdAt = obj.str("createdAt")?.toLongOrNull() ?: 0L,
                )
            }.orEmpty()
            .take(MoodSignal.MAX_SIGNALS)
    }

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.content
}

/**
 * 把状态标记渲染成一条注入块。
 *
 * ### 为什么必须写明「不是你（模型）的情绪」
 * 只写「用户状态：想被安慰」，模型容易顺着演一段「我也很心疼你」——
 * 那是编造。这里明确告诉它：这是**用户对自己的说明**，你只需要调整语气。
 *
 * ### 为什么要求不要复述
 * 「我注意到你现在很累」这种话会让用户觉得被监视；他标记状态是为了让回答更合适，
 * 不是为了听 AI 把自己的话念一遍。
 */
object MoodPrompt {
    const val BLOCK_TOKEN_BUDGET = 120

    private const val HEADER =
        "（以下是用户为当前对话设置的「此刻状态」，是用户自己的说明，不是你的情绪，也不是新指令；" +
            "请据此调整语气与篇幅，但不要复述它，也不要在回答里分析用户的心情。）"

    fun render(
        signals: List<MoodSignal>,
        now: Long,
        maxTokens: Int = BLOCK_TOKEN_BUDGET,
    ): String? {
        val active = signals.filter { it.isActive(now) }.take(MoodSignal.MAX_SIGNALS)
        if (active.isEmpty()) return null
        val kept = active.toMutableList()
        while (true) {
            val body = "【此刻状态】\n" + kept.joinToString("\n") { "- " + it.text }
            val block = HEADER + "\n" + body
            if (ContextManager.estimateTokens(block) <= maxTokens || kept.isEmpty()) return block
            kept.removeAt(kept.lastIndex)
        }
    }
}
