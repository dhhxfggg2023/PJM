package com.dhhxfggg.pjm.domain.ai.digest

import android.content.Context
import com.dhhxfggg.pjm.domain.ai.AiCredentialStore
import com.dhhxfggg.pjm.domain.ai.AiProviderStore
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.domain.util.callAwait
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 一次「不带工具、不流式」的补全结果。
 *
 * 后台任务不需要流式：没有界面在等它一个字一个字地出来，
 * 而流式解析要多一套 SSE 状态机 —— 那是聊天路径才需要的复杂度。
 */
sealed interface CompletionOutcome {
    data class Success(
        val text: String,
    ) : CompletionOutcome

    data class Failure(
        val message: String,
    ) : CompletionOutcome
}

/**
 * 一次性补全：给**指定**的服务档案与模型发一条最短的请求。
 *
 * ### 为什么不用 RemoteAiProvider
 * 那个实现只认「当前生效的档案」—— 它构造时直接读 loadActive。
 * 让后台摘要走它，就等于「用户选好的摘要模型被忽略，实际用了聊天模型」，
 * 而这个应用里「模型必须手动选」是一条硬规则。
 *
 * 所以这里另开一条**窄**通道：只做 chat/completions、不带 tools、不流式、
 * 输出上限固定。窄是有意的 —— 它要能被一眼看懂，而不是长成第二个聊天客户端。
 *
 * ### 失败一律收敛成 [CompletionOutcome.Failure]
 * 后台任务不该把异常抛进调用方的协程：摘要失败不能让聊天那一轮也跟着失败。
 */
@Singleton
class OneShotCompletion
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val providerStore: AiProviderStore,
    ) {
        private val client =
            OkHttpClient
                .Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                // 后台摘要是整段生成，给足时间；但也不能无限等，否则一次卡住就占着线程
                .readTimeout(90, TimeUnit.SECONDS)
                .build()

        /**
         * 发一条补全请求。
         *
         * @param providerId 服务档案 id（用户在设置里选的，不是「当前生效」）
         * @param modelId 模型 id
         * @param system 系统指令
         * @param user 用户正文
         * @param maxTokens 输出上限
         * @param timeoutMillis 这一次调用的硬超时；默认值与客户端读超时一致
         */
        suspend fun complete(
            providerId: String,
            modelId: String,
            system: String,
            user: String,
            maxTokens: Int = 900,
            timeoutMillis: Long = 90_000L,
        ): CompletionOutcome =
            withContext(Dispatchers.IO) {
                val profile = providerStore.load().firstOrNull { it.id == providerId }
                if (profile == null) return@withContext CompletionOutcome.Failure("选定的服务档案已不存在")
                if (profile.baseUrl.isBlank()) return@withContext CompletionOutcome.Failure("这个服务档案还没有地址")
                val body =
                    buildJsonObject {
                        put("model", JsonPrimitive(modelId))
                        put("stream", JsonPrimitive(false))
                        // 摘要要的是稳定复述，不是创意。温度调低能显著减少自由发挥
                        put("temperature", JsonPrimitive(0.2))
                        put("max_tokens", JsonPrimitive(maxTokens))
                        put(
                            "messages",
                            buildJsonArray {
                                add(
                                    buildJsonObject {
                                        put("role", JsonPrimitive("system"))
                                        put("content", JsonPrimitive(system))
                                    },
                                )
                                add(
                                    buildJsonObject {
                                        put("role", JsonPrimitive("user"))
                                        put("content", JsonPrimitive(user))
                                    },
                                )
                            },
                        )
                    }.toString()

                val request =
                    try {
                        Request
                            .Builder()
                            .url(profile.baseUrl.trimEnd('/') + "/chat/completions")
                            .apply {
                                // 本机 Ollama 这类服务不要 Key；空 Key 时不发 Authorization 头，
                                // 否则某些网关会因为「有个空令牌」直接 401
                                val key = AiCredentialStore.loadForProfile(context, profile.id)
                                if (key.isNotBlank()) header("Authorization", "Bearer " + key)
                            }.post(body.toRequestBody(JSON_MEDIA_TYPE))
                            .build()
                    } catch (e: Exception) {
                        PjmLogger.w(TAG, "补全请求地址非法", e)
                        return@withContext CompletionOutcome.Failure(e.message ?: "服务地址格式不正确")
                    }

                try {
                    // 用可取消的 enqueue 而不是阻塞 execute()：停止/删会话时立即断开连接释放线程。
                    val callRequest = request.newBuilder().build()
                    kotlinx.coroutines.withTimeout(timeoutMillis) {
                        client.callAwait(callRequest).use { response ->
                            val raw = response.body?.string().orEmpty()
                            if (!response.isSuccessful) {
                                PjmLogger.w(TAG, "补全失败：HTTP " + response.code + " " + raw.take(200))
                                return@withTimeout CompletionOutcome.Failure("HTTP " + response.code)
                            }
                            val text = extractText(raw)
                            if (text.isNullOrBlank()) {
                                return@withTimeout CompletionOutcome.Failure("模型没有返回内容")
                            }
                            CompletionOutcome.Success(text.trim())
                        }
                    }
                } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                    PjmLogger.w(TAG, "补全请求超过硬超时 " + timeoutMillis + "ms")
                    CompletionOutcome.Failure("请求超时（" + timeoutMillis + "ms）")
                } catch (e: TimeoutException) {
                    CompletionOutcome.Failure(e.message ?: "请求超时")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IOException) {
                    PjmLogger.w(TAG, "补全请求失败", e)
                    CompletionOutcome.Failure(e.message ?: "网络错误")
                }
            }

        /** 取 choices[0].message.content；形状不对返回 null（不猜别的字段） */
        private fun extractText(raw: String): String? =
            runCatching {
                val root = Json.parseToJsonElement(raw).jsonObject
                val choice = (root["choices"] as? JsonArray)?.firstOrNull()?.jsonObject ?: return null
                val message = choice["message"] as? JsonObject
                (message?.get("content") as? JsonPrimitive)?.contentOrNull
            }.getOrNull()

        private companion object {
            const val TAG = "OneShotCompletion"
            val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        }
    }
