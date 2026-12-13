package com.dhhxfggg.pjm.domain.ai.embedding

import android.content.Context
import com.dhhxfggg.pjm.domain.ai.AiCredentialStore
import com.dhhxfggg.pjm.domain.ai.AiProviderStore
import com.dhhxfggg.pjm.domain.util.PjmLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

sealed interface EmbeddingOutcome {
    /** 与输入一一对应的向量；[dimension] 是所有向量的长度 */
    data class Success(
        val vectors: List<FloatArray>,
        val dimension: Int,
    ) : EmbeddingOutcome

    data class Failure(
        val message: String,
    ) : EmbeddingOutcome
}

/**
 * 调 OpenAI 兼容的「/embeddings」接口。
 *
 * ### 为什么单独一条窄通道
 * 它只有「一串文本 → 一串向量」，不带工具、不流式、不带对话历史。
 * 复用聊天客户端会把它拖进 SSE、工具协议与计费统计里，而这里一个都不需要。
 *
 * ### 批次与失败
 * 一次最多 [BATCH_SIZE] 条：多数服务对单次 input 数量有限制，而全量索引
 * 可能有几千块。任何一批失败都返回 [EmbeddingOutcome.Failure] ——
 * 调用方会把已经算好的部分存下来，下次只补缺的。
 *
 * ### 维度不一致必须报错
 * 不同维度拼进同一个索引，余弦相似度会算出一个看起来正常、实际无意义的数。
 * 宁可整次失败，也不要悄悄写出一个坏索引。
 */
@Singleton
class EmbeddingClient
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val providerStore: AiProviderStore,
    ) {
        private val client =
            OkHttpClient
                .Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                // 建立索引时一次要算几十批；单批 30 秒已经足够宽松
                .readTimeout(30, TimeUnit.SECONDS)
                .build()

        suspend fun embed(
            providerId: String,
            modelId: String,
            texts: List<String>,
        ): EmbeddingOutcome =
            withContext(Dispatchers.IO) {
                if (texts.isEmpty()) return@withContext EmbeddingOutcome.Success(emptyList(), 0)
                val profile = providerStore.load().firstOrNull { it.id == providerId }
                if (profile == null) return@withContext EmbeddingOutcome.Failure("选定的服务档案已不存在")
                if (profile.baseUrl.isBlank()) return@withContext EmbeddingOutcome.Failure("这个服务档案还没有地址")

                val all = ArrayList<FloatArray>(texts.size)
                var dimension = -1
                for (batch in texts.chunked(BATCH_SIZE)) {
                    val body =
                        buildJsonObject {
                            put("model", JsonPrimitive(modelId))
                            put(
                                "input",
                                buildJsonArray {
                                    batch.forEach { add(JsonPrimitive(it)) }
                                },
                            )
                        }.toString()
                    val request =
                        Request
                            .Builder()
                            .url(profile.baseUrl.trimEnd('/') + "/embeddings")
                            .apply {
                                val key = AiCredentialStore.loadForProfile(context, profile.id)
                                if (key.isNotBlank()) header("Authorization", "Bearer " + key)
                            }.post(body.toRequestBody(JSON_MEDIA_TYPE))
                            .build()
                    try {
                        var failure: String? = null
                        client.newCall(request).execute().use { response ->
                            val raw = response.body?.string().orEmpty()
                            if (!response.isSuccessful) {
                                PjmLogger.w(TAG, "向量失败：HTTP " + response.code + " " + raw.take(200))
                                failure = "HTTP " + response.code
                                return@use
                            }
                            val parsed = parseVectors(raw)
                            if (parsed == null) {
                                failure = "返回格式不认识"
                                return@use
                            }
                            if (parsed.size != batch.size) {
                                failure = "返回的向量数量不对（要 " + batch.size + "，给 " + parsed.size + "）"
                                return@use
                            }
                            parsed.forEach { vector ->
                                if (dimension < 0) {
                                    dimension = vector.size
                                } else if (vector.size != dimension) {
                                    failure = "向量维度不一致"
                                    return@use
                                }
                            }
                            if (failure == null) all.addAll(parsed)
                        }
                        failure?.let { return@withContext EmbeddingOutcome.Failure(it) }
                    } catch (e: IOException) {
                        PjmLogger.w(TAG, "向量请求失败", e)
                        return@withContext EmbeddingOutcome.Failure(e.message ?: "网络错误")
                    }
                }
                EmbeddingOutcome.Success(all, dimension)
            }

        /**
         * 解析 data[].embedding。
         *
         * 有 index 时按它排序：协议允许服务端乱序返回，而「向量与文本对齐」
         * 是这里唯一的正确性前提 —— 错一位，整库检索都会张冠李戴。
         */
        private fun parseVectors(raw: String): List<FloatArray>? =
            runCatching {
                val root = Json.parseToJsonElement(raw).jsonObject
                val data = root["data"] as? JsonArray ?: return null
                val indexed = ArrayList<Pair<Int, FloatArray>>(data.size)
                data.forEachIndexed { fallbackIndex, element ->
                    val obj = element.jsonObject
                    val array = obj["embedding"] as? JsonArray ?: return null
                    val vector = FloatArray(array.size)
                    array.forEachIndexed { index, value ->
                        vector[index] = (value as? JsonPrimitive)?.content?.toFloatOrNull() ?: return null
                    }
                    if (vector.isEmpty()) return null
                    val index = (obj["index"] as? JsonPrimitive)?.content?.toIntOrNull() ?: fallbackIndex
                    indexed.add(index to vector)
                }
                // 只有全部带 index 时才排序；否则按返回顺序（多数服务如此）
                val allIndexed = data.all { (it as? JsonObject)?.get("index") != null }
                if (allIndexed) indexed.sortedBy { it.first }.map { it.second } else indexed.map { it.second }
            }.getOrNull()

        private companion object {
            const val TAG = "EmbeddingClient"

            /** 单次请求最多几条文本 */
            const val BATCH_SIZE = 16

            val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        }
    }
