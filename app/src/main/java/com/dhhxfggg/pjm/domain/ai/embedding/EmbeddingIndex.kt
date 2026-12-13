package com.dhhxfggg.pjm.domain.ai.embedding

import android.content.Context
import android.util.Base64
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.io.File
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 向量缓存：把文本算成向量、按内容哈希存起来、按余弦相似度比较。
 *
 * ### 为什么不存原始 float
 * 一条 1536 维的 float 向量是 6 KB；几千条就是几十 MB，JSON 还会再膨胀一倍。
 * 这里按**每条向量的最大绝对值**量化成 int8（再加一个 scale），
 * 体积降到四分之一，而余弦排序几乎不受影响（误差在 1% 量级）。
 *
 * ### 为什么按内容哈希而不是条目 id
 * 同一段文字可能同时出现在记忆与知识库里；按内容存只算一次。
 * 文本改了哈希就变，旧向量自然不会再被命中。
 *
 * ### 为什么换模型要清空
 * 不同模型、不同维度、甚至同维度不同训练目标的向量不可比。
 * 混在一起算出的相似度看起来正常，实际全是噪声。
 *
 * 所有方法都要求调用方在 IO 线程；这里不做线程切换，也不做 suspend ——
 * 它要能被纯函数式的排序逻辑直接使用。
 */
@Singleton
class EmbeddingIndex
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) {
        private val file = File(context.filesDir, "embedding_index.json")

        private val entries = LinkedHashMap<String, Stored>()
        private var modelKey: String? = null
        private var loaded = false

        /**
         * 绑定当前模型。换了模型就把旧向量丢掉（并删掉文件）。
         *
         * 删除是**立即**的：留着旧文件的话，下次切回旧模型会以为自己有索引，
         * 而实际缓存的是另一套向量。
         */
        @Synchronized
        fun ensureModel(key: String) {
            loadIfNeeded()
            if (modelKey == key) return
            entries.clear()
            modelKey = key
            runCatching { file.delete() }
        }

        @Synchronized
        fun contains(text: String): Boolean = entries.containsKey(hash(text))

        @Synchronized
        fun count(): Int = entries.size

        @Synchronized
        fun put(
            text: String,
            vector: FloatArray,
        ) {
            val stored = quantize(vector) ?: return
            val key = hash(text)
            // 重新放回队尾：淘汰按插入顺序，最近用到的应该活得久一点
            entries.remove(key)
            entries[key] = stored
            while (entries.size > MAX_ENTRIES) {
                val iterator = entries.keys.iterator()
                if (!iterator.hasNext()) break
                iterator.next()
                iterator.remove()
            }
        }

        /**
         * 文本与查询向量的余弦相似度。
         *
         * @return null = 这条文本还没算过向量，或维度对不上
         */
        @Synchronized
        fun cosine(
            text: String,
            query: FloatArray,
        ): Double? {
            val stored = entries[hash(text)] ?: return null
            if (stored.bytes.size != query.size) return null
            var dot = 0.0
            var queryNorm = 0.0
            stored.bytes.forEachIndexed { index, value ->
                // 存的是量化后的整数，点积必须乘回 scale，否则相似度会大出一个量级
                dot += value * stored.scale * query[index]
                queryNorm += query[index].toDouble() * query[index]
            }
            val denominator = stored.norm * sqrt(queryNorm)
            if (denominator <= 0.0) return 0.0
            return dot / denominator
        }

        /** 落盘；模型没绑定时什么都不做 */
        @Synchronized
        fun save() {
            val key = modelKey ?: return
            val payload =
                buildJsonObject {
                    put("version", JsonPrimitive(VERSION))
                    put("model", JsonPrimitive(key))
                    put(
                        "entries",
                        JsonArray(
                            entries.map { (hash, stored) ->
                                buildJsonObject {
                                    put("h", JsonPrimitive(hash))
                                    put("s", JsonPrimitive(stored.scale))
                                    put("v", JsonPrimitive(Base64.encodeToString(stored.bytes, Base64.NO_WRAP)))
                                }
                            },
                        ),
                    )
                }.toString()
            runCatching {
                file.parentFile?.mkdirs()
                // 先写临时文件再换名：写到一半被杀掉时，旧索引仍然完整
                val temp = File(file.parentFile, file.name + ".tmp")
                temp.writeText(payload, Charsets.UTF_8)
                if (!temp.renameTo(file)) {
                    file.writeText(payload, Charsets.UTF_8)
                    temp.delete()
                }
            }
        }

        /** 测试用：清空内存与文件 */
        @Synchronized
        fun reset() {
            entries.clear()
            modelKey = null
            loaded = true
            runCatching { file.delete() }
        }

        private fun loadIfNeeded() {
            if (loaded) return
            loaded = true
            if (!file.isFile) return
            val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return
            val root =
                runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
                    ?: return
            val version = (root["version"] as? JsonPrimitive)?.content?.toIntOrNull() ?: VERSION
            if (version != VERSION) return
            modelKey = (root["model"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() } ?: return
            val list = root["entries"] as? JsonArray ?: return
            list.forEach { element ->
                val obj = element as? JsonObject ?: return@forEach
                val hash = (obj["h"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() } ?: return@forEach
                val scale = (obj["s"] as? JsonPrimitive)?.content?.toFloatOrNull() ?: return@forEach
                val encoded = (obj["v"] as? JsonPrimitive)?.content ?: return@forEach
                val bytes = runCatching { Base64.decode(encoded, Base64.NO_WRAP) }.getOrNull() ?: return@forEach
                if (bytes.isEmpty()) return@forEach
                entries[hash] = Stored(bytes = bytes, scale = scale, norm = normOf(bytes, scale))
            }
        }

        private class Stored(
            val bytes: ByteArray,
            val scale: Float,
            val norm: Double,
        )

        private fun quantize(vector: FloatArray): Stored? {
            if (vector.isEmpty()) return null
            val max = vector.maxOf { abs(it) }
            // 全零向量没有方向，存了也只会得到 0 相似度
            if (max <= 0f) return null
            val scale = max / 127f
            val bytes =
                ByteArray(vector.size) { index ->
                    (vector[index] / scale).roundToInt().coerceIn(-127, 127).toByte()
                }
            return Stored(bytes = bytes, scale = scale, norm = normOf(bytes, scale))
        }

        private fun normOf(
            bytes: ByteArray,
            scale: Float,
        ): Double {
            var sum = 0.0
            bytes.forEach { value ->
                val v = value.toDouble()
                sum += v * v
            }
            return sqrt(sum) * scale
        }

        /** 内容哈希：取 SHA-256 前 16 字节，够用且比全量短一半 */
        private fun hash(text: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val bytes = digest.digest(text.trim().toByteArray(Charsets.UTF_8))
            return bytes.take(16).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
        }

        companion object {
            private const val VERSION = 1

            /**
             * 缓存上限。
             *
             * 4000 条 int8×1536 约 6 MB，JSON/base64 后约 8 MB。
             * 个人知识库（200 份、每份几十块）加几百条记忆通常在这个量级以内。
             */
            const val MAX_ENTRIES = 4_000
        }
    }
