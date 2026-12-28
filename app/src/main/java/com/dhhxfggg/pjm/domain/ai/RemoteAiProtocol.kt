package com.dhhxfggg.pjm.domain.ai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonArrayBuilder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.Response
import okio.ByteString.Companion.toByteString

/**
 * 清洗流式 delta 的正文增量。
 *
 * 有的模型（尤其经中转网关的推理模型）在多轮工具调用后会吐出**字面字符串 "null"**
 * 的增量（不是 JSON null，是 n-u-l-l 四个字符）。它一旦被拼进正文：
 *  1. 下一轮会作为历史回喂给模型；
 *  2. 模型看到自己说过 null，继续照抄，越滚越多——
 *     聊天里成片的 `nullnullnullnull` 就是这样滚出来的。
 *
 * 这里把「整块恰为 null」的增量丢掉，截断这条自我强化的链。
 * 只丢孤立的一整块：正常正文里出现 "null" 这个词（用户在问 JSON 的 null）
 * 是合法内容，"null" 不会独占整个 delta，不会被误删。
 */
internal fun sanitizeDelta(raw: String): String = if (raw.equals("null", ignoreCase = true)) "" else raw

/**
 * 从**已解析的**响应体里取服务端错误原文；不是错误体时返回 null。
 *
 * ### 为什么需要它
 * OpenAI 兼容协议把错误放在 `error` 字段里，但**状态码不一定是 4xx**：
 * 网关把上游的拒绝原样包一层 200 是常见做法，也有中转站把 401 变成 200。
 * 只按状态码判断会把它当成一次成功的请求 —— 流式路径解析不出任何增量，
 * 整轮的结论只剩一句「服务返回了空内容」，真正的理由（到底哪个字段不被接受）
 * 被丢掉，而「换个请求形状再试」的降级阶梯也因此停在第一档。
 *
 * 两种形状都认：`{"error":{"message":"…"}}` 与 `{"error":"…"}`。
 */
internal fun serverErrorOf(root: JsonObject): String? {
    val error = root["error"] ?: return null
    if (error is JsonNull) return null
    val text =
        when (error) {
            is JsonObject -> (error["message"] as? JsonPrimitive)?.content
            else -> (error as? JsonPrimitive)?.content
        }.orEmpty()
    // 没有 message 就整段给出去：网关自定义的错误体里常常只有 code / hint，
    // 丢掉它们等于把唯一可查的线索扔掉。
    return text.ifBlank { error.toString() }.take(300)
}

/** 响应体（原始字符串）里是否有服务端错误；不是 JSON、或没有 error 字段时返回 null */
internal fun serverErrorInBody(raw: String): String? = runCatching { serverErrorOf(Json.parseToJsonElement(raw).jsonObject) }.getOrNull()

/**
 * 这个异常是不是「2xx，但 Content-Type 不是 event-stream」。
 *
 * okhttp-sse 在那种情况下抛 `IOException("Invalid content-type: …")`，而没有给
 * 单独的异常类型 —— 回调里只有一个 [Throwable]。所以按文案判断。
 *
 * 判据只用来**放宽**降级阶梯（判错时的行为退回今天：不重试），
 * 不会造成任何新的失败，因此可以接受它依赖对方的实现细节。
 */
internal fun isInvalidEventStream(t: Throwable?): Boolean = t is java.io.IOException && t.message?.contains("content-type", ignoreCase = true) == true

/**
 * 这个响应是不是事件流（`text/event-stream`）。
 *
 * 与 [isInvalidEventStream] 一起用：那个认异常文案，这个认响应头。
 * 实测 okhttp-sse 在「2xx 但不是事件流」时传的异常是 **null**，
 * 只看异常会漏掉这一类网关（`RemoteAiProviderHttpTest` 钉着）。
 */
internal fun Response.isEventStream(): Boolean {
    val type = body?.contentType() ?: return false
    return type.type.equals("text", ignoreCase = true) && type.subtype.equals("event-stream", ignoreCase = true)
}

/**
 * 待配对的一条工具结果：调用标识、工具名、正文，以及**产出这次调用的推理过程**。
 *
 * 最后一项是为了满足 DeepSeek 思考模式的协议：声明了 tool_calls 的 assistant
 * 必须带回 `reasoning_content`。本项目不落库那条 assistant（它只有空正文 +
 * 调用清单），所以把推理过程存在配对的工具行上，装配时取回来。
 */
private data class PendingTool(
    val callId: String,
    val toolName: String,
    val content: String,
    val reasoning: String?,
)

/**
 * 服务端的拒绝原文里是否明确提到了思考强度。
 *
 * 判据故意做得**窄**：只认服务端原文里的 `reasoning`（大小写无关）。
 * 不要在这里加「猜测」——例如看到 `unsupported parameter` 就认定是它，
 * 那会把工具、max_tokens 之类的问题也误判成思考强度，跳过本来该试的档位。
 *
 * ### 必须排除 `reasoning_content`
 * 这是另一件事：DeepSeek 思考模式要求把上一轮的 `reasoning_content` 回传，
 * 漏了会 400 ——「The `reasoning_content` in the thinking mode must be passed back」。
 * 那不是「不支持思考强度」，按不支持处理会：
 * 1. 跳过后面本来能用的档位；
 * 2. 给用户一句**错误**的建议（「改成『不指定』」），照做也没用。
 * 实机复现过这条误判，见 2026-12-11 的聊天记录。
 */
internal fun isReasoningRejection(rejectDetail: String): Boolean =
    rejectDetail.contains("reasoning", ignoreCase = true) &&
        !rejectDetail.contains("reasoning_content", ignoreCase = true)

/**
 * 这一档是否该被跳过：服务端已拒绝思考强度，且这一档仍然要发它。
 *
 * 单独抽成函数是为了**能被测试钉住**：阶梯的整体行为依赖 HTTP 假网关，
 * 但「哪一档该跳过」这个判断是可以脱离网络验证的，而且它正是
 * 「时不时提示不支持思考强度」那条缺陷的修复点。
 */
internal fun shouldSkipVariant(
    withReasoning: Boolean,
    skipReasoning: Boolean,
): Boolean = skipReasoning && withReasoning

/**
 * 把 [AiRequest] 装配成 OpenAI 协议的 `messages` 数组。
 *
 * ### 工具结果**必须**配一条声明了 tool_calls 的 assistant 消息
 * OpenAI 协议规定：`role=tool` 的消息只能作为对**上一条 assistant
 * 消息里某个 tool_calls 条目**的回答。少了那条 assistant 消息，
 * 网关不报错、而是**静默丢掉这条 tool 消息** —— 模型因此完全看不到
 * 工具结果，回答「我无法查看日志」，而工具明明跑成功了、库里也存着完整结果。
 *
 * 本项目不把「提议调工具」的那条 assistant 消息落库（它对用户没有展示价值），
 * 所以这里**在装配请求时补出**它：连续的工具消息前，合成一条空正文 +
 * tool_calls 的 assistant 消息，id 取各条自己的 `toolCallId`。
 *
 * ### 为什么连续的 tool 消息共享一条 assistant
 * 逐条补会造出 `assistant([a]) / tool(a) / assistant([b]) / tool(b)`
 * 这种「一问一答拆成两轮」的形状 —— 协议上合法但语义被切碎，
 * 模型会以为中间又调了一次工具。
 *
 * 抽成顶层纯函数是为了能单独测：入参 → JSON，不需要 Context / OkHttp。
 */
internal fun buildMessages(
    request: AiRequest,
    /**
     * 是否回填 `reasoning_content`。
     *
     * **只在请求带 `tools` 时为 true** —— 这是 DeepSeek 思考模式的协议要求：
     * 带 `tools` 时每一轮 assistant 的 `reasoning_content` 都必须完整回传，
     * 漏了就是 400；不带 `tools` 时不需要，传了也会被忽略（但别的网关可能不认这个
     * 非标准字段，所以不带工具时**不发**）。
     */
    echoReasoning: Boolean = false,
    /**
     * 请求里是否带了 `tools`。
     *
     * `assistant.tool_calls` / `role=tool` 只有在同一个请求里声明了 `tools` 时才成立。
     * 不带工具时仍然回放它们会造出一个协议上自相矛盾的请求：
     * - DeepSeek 思考模式：带 tool_calls 的 assistant 必须回传 reasoning_content，
     *   而「不带工具」这一档正是为了绕开不受支持的字段，结果反而被 400 拦住；
     * - 不支持函数调用的网关：tool 消息要么被拒、要么被静默丢掉。
     *
     * 所以调用方在 `buildRequestBody` 里让两者同进同退：没带 tools 时，
     * 工具段退化成一条**普通 assistant 文本**（说明这里曾有工具调用、结果被省略），
     * 而不是假装还能回放。这是「让对话能继续」的取舍：宁可丢一段工具输出，
     * 也不要为了它把整轮卡死在 400 上。
     */
    replayToolCalls: Boolean = true,
): JsonArray {
    // 连续工具消息的缓冲：(tool_call_id, 工具名, 正文, 这一轮产出这些调用的推理过程)
    val pending = mutableListOf<PendingTool>()

    // 把攒着的工具段整体冲进 sink。
    //
    // 参数类型是 JsonArrayBuilder 而不是 JsonArray：这一组消息要**按序拼进**
    // 正在构造的数组里，不是拼成一个独立数组再合并。
    fun flushTools(sink: kotlinx.serialization.json.JsonArrayBuilder) {
        if (pending.isEmpty()) return
        // ### 两种情况不能原样回放工具段
        //
        // 1. **请求没带 tools**（`replayToolCalls = false`）：
        //    assistant.tool_calls / role=tool 与「没有 tools 的请求」互相矛盾。
        //    降级阶梯的 no-tools 档正是为了绕开不被接受的字段，若这里继续回放
        //    工具调用，就会把一个普通 400 变成「reasoning_content 必须回传」的
        //    假错 —— 用户最后看到的错误完全指不到真正的原因。
        // 2. **拿不到推理过程**：带 tools 的请求里，声明了 tool_calls 的 assistant
        //    必须带回 `reasoning_content`（DeepSeek 思考模式）。没有它的两种情况：
        //    修复前落库的老数据、以及模型这次根本没吐推理（部分网关不返回）。
        //    这时发空串照样 400 —— 实机见到过：同一句话，历史里有这种行就必定失败，
        //    换一个新会话就正常。
        //
        // 两种都整组退化成**一条普通 assistant 文本**：它没有 tool_calls，
        // 也就不触发「必须回传推理过程」的校验。工具输出会被省略 ——
        // 这是有意的取舍：让对话能继续，而不是为了保留一段旧工具输出卡死整轮。
        val replayable =
            replayToolCalls && (!echoReasoning || pending.any { !it.reasoning.isNullOrBlank() })
        if (!replayable) {
            sink.add(
                buildJsonObject {
                    put("role", JsonPrimitive("assistant"))
                    put(
                        "content",
                        JsonPrimitive(
                            "（此处曾调用工具 " +
                                pending.joinToString("、", transform = { it.toolName }) +
                                "，但这些调用与结果无法在本次请求里回放，已省略）",
                        ),
                    )
                },
            )
            pending.clear()
            return
        }
        // 1. 先把「声明了这些调用的 assistant」补出来
        sink.add(
            buildJsonObject {
                put("role", JsonPrimitive("assistant"))
                // 只调工具、还没有正文 —— 空串而不是 null，
                // 部分网关对 null content 的容忍度不一致。
                put("content", JsonPrimitive(""))
                if (echoReasoning) {
                    // 这一轮「为什么去调工具」的思考过程。DeepSeek 要求它随
                    // 声明了 tool_calls 的 assistant 一起回传，否则 400。
                    put("reasoning_content", JsonPrimitive(pending.firstNotNullOfOrNull { it.reasoning } ?: ""))
                }
                put(
                    "tool_calls",
                    buildJsonArray {
                        pending.forEach { call ->
                            add(
                                buildJsonObject {
                                    put("id", JsonPrimitive(call.callId))
                                    put("type", JsonPrimitive("function"))
                                    put(
                                        "function",
                                        buildJsonObject {
                                            // 名字必须和 tool 消息背后的工具一致，
                                            // 否则网关会判成无效请求。
                                            put("name", JsonPrimitive(call.toolName))
                                            // 当初的参数没有落库，给空对象不撒谎 ——
                                            // 模型靠 tool 正文本身就能继续。
                                            put("arguments", JsonPrimitive("{}"))
                                        },
                                    )
                                },
                            )
                        }
                    },
                )
            },
        )
        // 2. 再把这些工具结果逐条放上去
        pending.forEach { tool ->
            sink.add(
                buildJsonObject {
                    put("role", JsonPrimitive("tool"))
                    put("content", JsonPrimitive(tool.content))
                    put("tool_call_id", JsonPrimitive(tool.callId))
                },
            )
        }
        pending.clear()
    }

    // 本轮的图片输入：单图协议位 + 多图附件合并成一个清单。
    // 合并是为了让它们落进**同一条**多模态消息；拆成两条会变成两次发言。
    val visionImages =
        buildList {
            request.inputImage?.takeIf { it.isNotEmpty() }?.let {
                val mime = request.inputMimeType?.takeIf { m -> m.isNotBlank() } ?: "image/jpeg"
                add(ToolImage(it, mime))
            }
            addAll(request.inputImages)
        }

    // 有图时本轮提问要随图合并发出，因此 history 中**最后一条**同内容的用户消息要跳过。
    //
    // 只认最后一条，不按内容全局去重：用户连着两次问「继续」是正常的，
    // 两条都该保留。真正要丢弃的只有「本轮那句话在 history 里的副本」。
    val currentTurnDedupIndex =
        if (visionImages.isNotEmpty() && !request.inputText.isNullOrBlank()) {
            request.history.indexOfLast { it.role == AiTurn.ROLE_USER && it.content == request.inputText }
        } else {
            -1
        }

    return buildJsonArray {
        add(
            buildJsonObject {
                put("role", JsonPrimitive("system"))
                put("content", JsonPrimitive(request.prompt))
            },
        )
        request.history.forEachIndexed { historyIndex, message ->
            val callId = message.toolCallId?.takeIf { it.isNotBlank() }
            // 有图时，本轮那条提问会随图合并成一条 multimodal 消息（见下），
            // 所以 history 里与它**同一条**的用户消息要在这里跳过。
            //
            // 为什么去重放在这一层：装配函数自己就该保证「一句话只发一次」，
            // 依赖调用方先把历史裁剪干净，等于把不变量交给了每个调用点 ——
            // 漏一处就是模型收到两遍同样的问题。
            if (historyIndex == currentTurnDedupIndex) return@forEachIndexed
            if (message.isToolResult) {
                if (callId == null) {
                    // 没有调用标识的老数据无法配对：在配对上下文里它是无效消息，
                    // 发出去只会被网关拒（400）或被静默丢弃。降级成一段**明确的说明**
                    // 比悄悄丢掉更诚实 —— 模型知道这里曾有工具输出，只是读不到内容。
                    add(
                        buildJsonObject {
                            put("role", JsonPrimitive("assistant"))
                            put("content", JsonPrimitive("（此处有一条工具输出，但缺少调用标识，无法配对）"))
                            if (echoReasoning) put("reasoning_content", JsonPrimitive(""))
                        },
                    )
                } else {
                    pending.add(PendingTool(callId, message.toolName ?: "tool", message.content, message.reasoning))
                }
                return@forEachIndexed
            }
            // 遇到非工具消息：先把攒着的工具段整体冲出去
            flushTools(this)
            // 文档直传：这条消息引用了服务端的文件 id（先上传解析、再引用）。
            // 必须**每一轮**都带上：服务端只认 file_id，历史里丢了引用，
            // 模型从这一轮起就看不到那份文档了。
            if (message.fileIds.isNotEmpty()) {
                addUserContentParts(
                    sink = this,
                    text = message.content,
                    images = message.images,
                    fileIds = message.fileIds,
                )
                return@forEachIndexed
            }
            if (message.images.isNotEmpty()) {
                // 工具取回的图片：作为一条多模态 user 消息，content 是文本 + 多张图。
                // 这样模型在看到工具文本结果后能真正"看见"这些图。
                addMultimodalUser(this, message.content, message.images)
            } else {
                add(
                    buildJsonObject {
                        put("role", JsonPrimitive(message.role))
                        put("content", JsonPrimitive(message.content))
                        // 带工具时，**每一条** assistant 都要回填 reasoning_content，
                        // 包括「这一轮没调工具」的最终回答 —— 官方文档明确要求
                        // 「even for turns where the model did not perform a tool call」。
                        // 老数据没有推理过程时发空串：服务端校验的是有没有回传。
                        if (echoReasoning && message.role == AiTurn.ROLE_ASSISTANT) {
                            put("reasoning_content", JsonPrimitive(message.reasoning ?: ""))
                        }
                    },
                )
            }
        }
        flushTools(this)
        // 本轮提问：有图时由下面的多模态分支**一并**发出，
        // 这里不能先发一条纯文本 —— 否则图文同时存在时同一句话会发两遍，
        // 模型会以为用户把问题重复说了一次。
        // 用合并后的清单判断有没有图：只看 `inputImage` 会漏掉聊天附件
        // （`inputImages`）—— 那样本轮提问会被当成纯文本先发一次，
        // 而图片分支又认为「没图」，整批附件就此静默消失。
        val hasImage = visionImages.isNotEmpty()
        request.inputText?.takeIf { it.isNotBlank() && !hasImage }?.let {
            add(
                buildJsonObject {
                    put("role", JsonPrimitive("user"))
                    put("content", JsonPrimitive(it))
                },
            )
        }
        // 图片输入：必须是**一条** user 消息，content 是数组（文本 + 图片）。
        //
        // ### 为什么不能拆成两条
        // OpenAI 多模态协议里，`content` 数组的各个 part 属于同一次发言。
        // 拆成「一条文本 + 一条图片」会变成两次发言，模型会把它们当成
        // 用户先后说的两句话 —— 模型会回答「你发的图我还没看到」
        // 或者只回应文字部分。
        //
        // ### 为什么用 base64 而不是 URL
        // 图片来自资源柜，就在本机 —— 没有可让服务端拉取的公网地址。
        // `data:` URL 是唯一能让远端模型看到本机图片的方式。
        if (visionImages.isNotEmpty()) {
            // **两个通道一起发**：`inputImage`（历史协议位）与 `inputImages`
            // （聊天附件/PDF 渲染页）合并成同一条多模态消息。
            // 只发单数位是这段装配曾经的漏洞：附件算进了 `visionImages`，
            // 却从未参与发送 —— 模型看不到用户发的任何图，而 `hasImages`
            // 仍为 true，视觉降级还会被无谓触发。
            addMultimodalUser(
                this,
                request.inputText?.takeIf { it.isNotBlank() },
                visionImages,
            )
        }
    }
}

/**
 * 追加一条「内容由多块组成」的 user 消息：文本 + 文档引用 + 图片。
 *
 * ### 为什么三者必须在同一条消息里
 * OpenAI 多模态协议里，`content` 数组的各个 part 属于**同一次发言**。
 * 拆成「一条文本 + 一条图片」会让模型以为用户分两次说话，
 * 表现就是回答「你发的图我还没看到」。
 *
 * ### 文档用 file_id 而不是内容
 * 支持文件直传的服务（DeepSeek）只接受已经上传解析过的 `file_id`，
 * 请求里带文件内容会被拒。上传发生在发送时，见 `ChatService.uploadDocuments`。
 */
private fun addUserContentParts(
    sink: JsonArrayBuilder,
    text: String?,
    images: List<ToolImage> = emptyList(),
    fileIds: List<String> = emptyList(),
) {
    sink.add(
        buildJsonObject {
            put("role", JsonPrimitive("user"))
            put(
                "content",
                buildJsonArray {
                    if (!text.isNullOrBlank()) {
                        add(
                            buildJsonObject {
                                put("type", JsonPrimitive("text"))
                                put("text", JsonPrimitive(text))
                            },
                        )
                    }
                    fileIds.forEach { id ->
                        add(
                            buildJsonObject {
                                put("type", JsonPrimitive("file"))
                                put("file", buildJsonObject { put("file_id", JsonPrimitive(id)) })
                            },
                        )
                    }
                    images.forEach { image ->
                        // 用 okio 的 Base64（纯 JVM 可执行）：与 android.util.Base64.NO_WRAP 等价，不引入换行，
                        // 且让多模态消息装配能脱离 Robolectric 做纯 JVM 协议回归。
                        val dataUrl = "data:${image.mimeType};base64," + image.bytes.toByteString().base64()
                        add(
                            buildJsonObject {
                                put("type", JsonPrimitive("image_url"))
                                put(
                                    "image_url",
                                    buildJsonObject { put("url", JsonPrimitive(dataUrl)) },
                                )
                            },
                        )
                    }
                },
            )
        },
    )
}

/** 只带图片的多模态消息（工具取回的图片） */
private fun addMultimodalUser(
    sink: JsonArrayBuilder,
    text: String?,
    images: List<ToolImage>,
) {
    addUserContentParts(sink = sink, text = text, images = images)
}

/**
 * 是否该做「去掉图片」的降级重试。
 *
 * 三个条件缺一不可：请求确实带图、服务端明确拒绝（4xx）、且之前确实失败了。
 * 网络错误/超时/5xx 的 [lastRejected] 是 false，不会被误判成「模型不支持看图」。
 */
internal fun shouldRetryWithoutVision(
    last: AiResult,
    lastRejected: Boolean,
    request: AiRequest,
): Boolean = last !is AiResult.Success && lastRejected && request.hasImages
