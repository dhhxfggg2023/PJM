package com.dhhxfggg.pjm.domain.ai.digest

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.domain.util.contextScopedDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import javax.inject.Inject
import javax.inject.Singleton

private val Context.sessionDigestDataStore by contextScopedDataStore(
    name = "session_digests",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/**
 * 一个会话的滚动摘要。
 *
 * @property summary 摘要正文（回喂给模型的**数据**，不是指令）
 * @property coveredThroughId 摘要已经覆盖到哪条消息（含）。装配请求时 id 小于等于它的消息全部丢掉
 * @property coveredTurns 已经被摘要吞掉的轮数（界面用来显示「省了多少」）
 * @property updatedAt 上次更新时间（界面显示与冷数据淘汰用）
 */
data class SessionDigest(
    val summary: String,
    val coveredThroughId: Long,
    val coveredTurns: Int,
    val updatedAt: Long,
)

/**
 * 会话摘要的持久化。
 *
 * ### 为什么整份塞一个 JSON 而不是一条会话一个键
 * 会话会被删、会被整体清空。一条一个键时，「删会话」要精确地知道键名、
 * 「清空」要遍历全部键，两处漏一个就留下读不出来的死数据。
 * 一个 JSON 对象里维护映射之后，删与清空都是「从映射里去掉一项」，
 * 而且写入天然是原子的（一个 Preferences 键一次写）。
 *
 * ### 为什么要有会话数上限
 * 摘要跟着会话走，而用户可以开几百个会话。每个摘要按 1200 字算，
 * 全部留着就是几百 KB 的 DataStore —— 读取时要整段反序列化，
 * 而装配请求是每轮都要跑的路径。上限之外按「最久没更新」淘汰。
 */
@Singleton
class SessionDigestStore
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) {
        private val dataStore get() = context.applicationContext.sessionDigestDataStore

        /** 全部摘要（热流；界面显示条数用） */
        val all: Flow<Map<String, SessionDigest>> = dataStore.data.map { decode(it[KEY_DIGESTS]) }

        suspend fun load(sessionId: String): SessionDigest? = all.first()[sessionId]

        suspend fun count(): Int = all.first().size

        /** 写入一个会话的摘要；超过 [MAX_SESSIONS] 时淘汰最久没更新的 */
        suspend fun save(
            sessionId: String,
            digest: SessionDigest,
        ) {
            if (sessionId.isBlank() || digest.summary.isBlank()) return
            dataStore.edit { prefs ->
                val current = decode(prefs[KEY_DIGESTS])
                val next = current.toMutableMap()
                next[sessionId] = digest
                prefs[KEY_DIGESTS] = encode(trim(next))
            }
        }

        /** 会话被删除时调用 */
        suspend fun remove(sessionId: String) {
            dataStore.edit { prefs ->
                val current = decode(prefs[KEY_DIGESTS])
                if (!current.containsKey(sessionId)) return@edit
                prefs[KEY_DIGESTS] = encode(current - sessionId)
            }
        }

        /** 清空全部聊天记录时调用 */
        suspend fun clearAll() {
            dataStore.edit { it.remove(KEY_DIGESTS) }
        }

        /** 保留最近更新的 [MAX_SESSIONS] 个会话 */
        private fun trim(items: Map<String, SessionDigest>): Map<String, SessionDigest> {
            if (items.size <= MAX_SESSIONS) return items
            return items.entries
                .sortedByDescending { it.value.updatedAt }
                .take(MAX_SESSIONS)
                .associate { it.key to it.value }
        }

        private fun encode(items: Map<String, SessionDigest>): String =
            buildJsonObject {
                put("v", JsonPrimitive(VERSION))
                put(
                    "items",
                    buildJsonObject {
                        items.forEach { (sessionId, digest) ->
                            put(
                                sessionId,
                                buildJsonObject {
                                    put("summary", JsonPrimitive(digest.summary))
                                    put("covered", JsonPrimitive(digest.coveredThroughId))
                                    put("turns", JsonPrimitive(digest.coveredTurns))
                                    put("at", JsonPrimitive(digest.updatedAt))
                                },
                            )
                        }
                    },
                )
            }.toString()

        /**
         * 解码。
         *
         * 单条坏掉跳过它、整段读不懂回空映射：摘要是**可以重建**的缓存，
         * 但它一旦被读成「会话没有摘要」，模型就会重新看到全部历史 ——
         * 费用上去而用户没有感觉。所以坏数据的处理要**保守**：
         * 只丢读不出来的那一条，其余照旧。
         */
        private fun decode(raw: String?): Map<String, SessionDigest> {
            if (raw.isNullOrBlank()) return emptyMap()
            val root =
                runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrElse {
                    logDecodeFailure(IllegalStateException("整段摘要不是合法 JSON 对象", it))
                    null
                } ?: return emptyMap()
            val version = (root["v"] as? JsonPrimitive)?.longOrNull ?: VERSION.toLong()
            if (version != VERSION.toLong()) {
                logDecodeFailure(IllegalStateException("摘要版本不匹配：$version（期望 $VERSION），整段忽略"))
                return emptyMap()
            }
            val items =
                (root["items"] as? JsonObject) ?: run {
                    logDecodeFailure(IllegalStateException("摘要缺少 items 对象，整段忽略"))
                    return emptyMap()
                }
            val out = mutableMapOf<String, SessionDigest>()
            items.forEach { (sessionId, element) ->
                val obj = element as? JsonObject
                if (obj == null) {
                    logDecodeFailure(IllegalStateException("会话 $sessionId 的摘要不是 JSON 对象，已跳过该条"))
                    return@forEach
                }
                val summary = (obj["summary"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                if (summary.isBlank()) {
                    logDecodeFailure(IllegalStateException("会话 $sessionId 的摘要正文为空，已跳过该条"))
                    return@forEach
                }
                out[sessionId] =
                    SessionDigest(
                        summary = summary,
                        coveredThroughId = (obj["covered"] as? JsonPrimitive)?.longOrNull ?: 0L,
                        coveredTurns = ((obj["turns"] as? JsonPrimitive)?.longOrNull ?: 0L).toInt(),
                        updatedAt = (obj["at"] as? JsonPrimitive)?.longOrNull ?: 0L,
                    )
            }
            return out
        }

        companion object {
            /** 最多给多少个会话留摘要 */
            const val MAX_SESSIONS = 40

            /** 摘要正文的硬上限：它每轮都要进请求，太长就变成新的膨胀源 */
            const val MAX_SUMMARY_CHARS = 1_200

            private const val VERSION = 1

            private val KEY_DIGESTS = stringPreferencesKey("digests")

            /** 诊断用：读不懂时打一条日志，别静默 */
            internal fun logDecodeFailure(t: Throwable) {
                PjmLogger.w("SessionDigestStore", "摘要解码失败", t)
            }
        }
    }
