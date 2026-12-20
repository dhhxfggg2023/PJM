package com.dhhxfggg.pjm.domain.ai

import android.content.Context
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.domain.util.callAwait
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 把文件上传到服务端的 Files 接口，换回一个 `file_id`。
 *
 * ### 为什么需要它
 * `chat/completions` 协议里没有「文档内容」这种内容块 —— 只有
 * `image_url`（图片）和 `file`（**文件引用**）。OpenAI 的 chat 接口只接受
 * PDF，且可以内联 base64；DeepSeek 则明确要求**先上传解析**、之后只能引用 `file_id`
 * （不支持在请求里直接塞文件内容）。
 * 所以「让模型原生读 PDF」在 DeepSeek 上必须走这一步。
 *
 * ### 为什么解析耗时也在这里
 * DeepSeek 的上传是**同步解析**：文件解析完成后才返回 `file_id`，
 * 期间不返回任何数据（官方要求客户端超时按「上传 + 解析」算）。
 * 因此这里的读超时给到 120 秒，且调用方要在发送前显式等它 ——
 * 没有「先发再补」这种玩法：请求里引用的必须是已经存在的 id。
 *
 * ### 失败怎么办
 * 返回 null，调用方回落到「渲染成图片」那条路（见 `ChatService.visionInputsOf`）。
 * 不抛异常：上传失败只该降级，不该让整条消息发不出去。
 */
@Singleton
class AiFileUploader
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) {
        private val client: OkHttpClient by lazy {
            OkHttpClient
                .Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                // 上传 + 服务端解析可能要一分多钟（DeepSeek 文档：解析超时 120s）
                .readTimeout(UPLOAD_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .writeTimeout(UPLOAD_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .build()
        }

        /**
         * 上传一个文件。
         *
         * @param baseUrl 服务地址（与对话请求同一个 baseUrl）
         * @param profileId 档案 id，用来取它自己的 Key（不同服务商的 Key 不通用）
         * @param purpose 服务端要求的用途：DeepSeek 的 PDF 用 `text_recognition`，
         *   纯文本文件用 `user_data`；OpenAI 一律 `user_data`。由 [AiProviderProfile.filePurpose] 决定。
         * @return 服务端给的 file id；失败返回 null
         */
        suspend fun upload(
            baseUrl: String,
            profileId: String,
            purpose: String,
            file: File,
            mime: String?,
        ): String? =
            withContext(Dispatchers.IO) {
                if (!file.isFile) return@withContext null
                val apiKey = runCatching { AiCredentialStore.loadForProfile(context, profileId) }.getOrNull().orEmpty()
                // DeepSeek 要求 purpose 字段在 file **之前** 发送，MultipartBody 按添加顺序编码，
                // 所以这里顺序不能调换。
                val body =
                    MultipartBody
                        .Builder()
                        .setType(MultipartBody.FORM)
                        .addFormDataPart("purpose", purpose)
                        .addFormDataPart(
                            "file",
                            file.name,
                            file.asRequestBody(mime?.toMediaTypeOrNull()),
                        ).build()
                val url = baseUrl.trimEnd('/') + "/files"
                // 请求构建也在 runCatching 内：baseUrl 含全角字符/空格时 Request.Builder().url 会抛
                // IllegalArgumentException，而契约是「失败返回 null，调用方降级为渲染成图片」。
                val request =
                    runCatching {
                        Request
                            .Builder()
                            .url(url)
                            .post(body)
                            .apply { if (apiKey.isNotEmpty()) header("Authorization", "Bearer $apiKey") }
                            .build()
                    }.getOrElse { e ->
                        PjmLogger.w(TAG, "文件上传地址不合法: $url", e)
                        return@withContext null
                    }
                try {
                    // 走 callAwait 而不是阻塞式 execute()：上传 + 服务端解析最长 150 秒，
                    // execute() 不读协程取消状态 —— 用户按「停止」之后它照样占着连接，
                    // 界面要等满 150 秒才算把这条消息收场。callAwait 在取消时
                    // 直接把这次 call 撤掉，取消会真的落到连接上。
                    client.callAwait(request).use { response ->
                        val text = response.body?.string().orEmpty()
                        if (!response.isSuccessful) {
                            PjmLogger.w(TAG, "文件上传被拒 ${response.code}: $text")
                            return@withContext null
                        }
                        parseFileId(text)
                    }
                } catch (e: CancellationException) {
                    // 取消不是「上传失败」：原样抛出去，由调用方按取消处理。
                    throw e
                } catch (e: Exception) {
                    PjmLogger.w(TAG, "文件上传失败", e)
                    null
                }
            }

        /** 从响应里取 `id`（OpenAI 与 DeepSeek 都是这个字段名） */
        private fun parseFileId(raw: String): String? =
            runCatching {
                val obj = Json.parseToJsonElement(raw) as? JsonObject
                (obj?.get("id") as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
            }.getOrNull()

        private companion object {
            const val TAG = "AiFileUploader"

            /** 与 DeepSeek 文档里的解析超时对齐（120s），再留一点余量 */
            const val UPLOAD_TIMEOUT_SECONDS = 150L
        }
    }
