package com.dhhxfggg.pjm.domain.ai

import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.domain.util.UiText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 连通性自检：发一个最小的请求，确认「地址 + Key + 模型名」这套配置真的能用。
 *
 * ### 为什么需要它
 * 填完地址和 Key 之后，用户**无法判断**这套配置对不对 ——
 * 不发一次真实请求，所有配置错误（地址打错、Key 过期、模型名不存在）
 * 都要等到真正聊天时才暴露，那时用户已经写了一堆话。
 *
 * 配好模型后提供「测试连通性」按钮，当场试一次。
 *
 * ### 为什么发**最小**的请求
 * 自检的目的是验证连通性，不是看模型答得好不好。
 * 所以只发一句「hi」并限制输出长度 —— 成本最低，也不会把用户的额度烧掉。
 */
@Singleton
class AiProviderTester
    @Inject
    constructor() {
        private val client =
            OkHttpClient
                .Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .build()

        /**
         * 测一次连通性。
         *
         * @return 成功时给出模型的回话（用来证明链路真的通了）；失败时给出**可执行**的原因
         */
        suspend fun test(
            baseUrl: String,
            model: String,
            apiKey: String?,
        ): TestResult =
            withContext(Dispatchers.IO) {
                if (baseUrl.isBlank()) {
                    return@withContext TestResult.Failed(AiFailureMessages.str(R.string.ai_err_tester_blank_url))
                }
                if (model.isBlank()) {
                    return@withContext TestResult.Failed(AiFailureMessages.str(R.string.ai_err_tester_blank_model))
                }
                val endpoint = baseUrl.trimEnd('/') + "/chat/completions"
                // 整段（**包括建请求**）都包在 runCatching 里：
                // `Request.Builder().url(...)` 遇到非法地址会直接抛，
                // 而它是普通异常 —— 在协程里抛出就一路冒到 Main 变成崩溃。
                // 「地址打错了」是最常见的用户输入，绝不该崩 App。
                runCatching {
                    val request =
                        Request
                            .Builder()
                            .url(endpoint)
                            .header("Content-Type", "application/json")
                            .apply {
                                if (!apiKey.isNullOrBlank()) header("Authorization", "Bearer " + apiKey)
                            }.post(buildProbeBody(model).toRequestBody(JSON_MEDIA_TYPE))
                            .build()
                    client.newCall(request).execute().use { response ->
                        val text = response.body?.string().orEmpty()
                        if (!response.isSuccessful) {
                            // 把服务端的原文带回来：401/404/400 的原因就在里面，
                            // 换成自己的话术只会让用户更困惑。
                            val detail = text.take(200).trim()
                            return@use TestResult.Failed(
                                if (detail.isNotBlank()) {
                                    AiFailureMessages.template(R.string.ai_err_tester_http_detail, AiFailureMessages.num(response.code), AiFailureMessages.lit(detail))
                                } else {
                                    AiFailureMessages.template(R.string.ai_err_tester_http, AiFailureMessages.num(response.code))
                                },
                            )
                        }
                        TestResult.Success(parseReply(text))
                    }
                }.getOrElse {
                    PjmLogger.w(TAG, "连通性自检失败", it)
                    TestResult.Failed(AiFailureMessages.raw(it.message ?: it.javaClass.simpleName))
                }
            }

        /** 自检请求体：一句「hi」，最多四个字 */
        private fun buildProbeBody(model: String): String =
            buildJsonObject {
                put("model", JsonPrimitive(model))
                put(
                    "messages",
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put("role", JsonPrimitive("user"))
                                put("content", JsonPrimitive("hi"))
                            },
                        )
                    },
                )
                // 只让它说一个字：自检要的是「通不通」，不是「答得好不好」
                put("max_tokens", JsonPrimitive(4))
            }.toString()

        /** 从响应里取模型回的第一句话 */
        private fun parseReply(body: String): String =
            runCatching {
                val root = Json.parseToJsonElement(body).jsonObject
                val choices = root["choices"] as? JsonArray ?: return@runCatching ""
                val first = choices.firstOrNull()?.jsonObject ?: return@runCatching ""
                val message = first["message"]?.jsonObject ?: return@runCatching ""
                message["content"]?.jsonPrimitive?.content.orEmpty()
            }.getOrElse {
                PjmLogger.w(TAG, "解析自检响应失败", it)
                ""
            }

        /** 自检结果 */
        sealed class TestResult {
            /** 通了；[reply] 是模型回的内容（可能为空，那也说明链路是通的） */
            data class Success(
                val reply: String,
            ) : TestResult()

            /** 没通；[reason] 可延迟本地化：宿主原因走资源，服务端原文/异常原样透传 */
            data class Failed(
                val reason: UiText,
            ) : TestResult()
        }

        companion object {
            private const val TAG = "AiProviderTester"
            private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        }
    }
