package com.dhhxfggg.pjm.domain.plugin

import android.util.Base64
import com.dhhxfggg.pjm.domain.ai.AiMessage
import com.dhhxfggg.pjm.domain.ai.AiModelEntry
import com.dhhxfggg.pjm.domain.ai.AiReasoningEffort
import com.dhhxfggg.pjm.domain.ai.AiRequest
import com.dhhxfggg.pjm.domain.ai.AiResult
import com.dhhxfggg.pjm.domain.ai.AiTokenUsage
import com.dhhxfggg.pjm.domain.ai.AiToolCall
import com.dhhxfggg.pjm.domain.ai.ToolImage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * 宿主 ↔ 插件之间 `chat.stream` 调用的 JSON 编解码。
 *
 * 纯函数、无 Android 依赖（Base64 用 android.util，JVM 单测走 Robolectric 或仅测无图路径）。
 * 输入是宿主领域对象，输出是稳定 JSON 文本；插件侧只认这些字段名。
 */
object PjmPluginWireCodec {
    /** 把一次 [AiRequest] 编成插件能读懂的参数对象 */
    fun encodeChatArgs(
        model: String,
        effort: AiReasoningEffort?,
        request: AiRequest,
        toolsJson: String?,
    ): String =
        buildJsonObject {
            put("model", JsonPrimitive(model))
            effort?.let { put("effort", JsonPrimitive(it.wire)) }
            put("maxOutputChars", JsonPrimitive(request.maxOutputChars))
            put("prompt", JsonPrimitive(request.prompt))
            // 同一条 system prompt 再显式发一份到 "system"。
            //
            // 插件是 Anthropic 协议，system 走**顶层字段**而不是 messages 里的一条。
            // 只发 "prompt" 时字段名有歧义：宿主这边它指 system prompt，
            // 插件那边却容易当成「用户这句话」。实测就是这样 —— system prompt
            // （身份 + 工具安全约束）被整段丢掉，模型既不知道自己在 PJM 里，
            // 也收不到工具信封的安全说明。显式发一份消掉这个歧义。
            put("system", JsonPrimitive(request.prompt))
            put("inputText", request.inputText?.let(::JsonPrimitive) ?: kotlinx.serialization.json.JsonNull)
            put(
                "inputImages",
                buildJsonArray {
                    request.inputImage?.takeIf { it.isNotEmpty() }?.let {
                        add(imageJson(ToolImage(it, request.inputMimeType ?: "image/jpeg")))
                    }
                    request.inputImages.forEach { add(imageJson(it)) }
                },
            )
            put(
                "history",
                buildJsonArray {
                    request.history.forEach { add(historyJson(it)) }
                },
            )
            put("toolsJson", toolsJson?.let(::JsonPrimitive) ?: kotlinx.serialization.json.JsonNull)
        }.toString()

    private fun historyJson(message: AiMessage): JsonObject =
        buildJsonObject {
            put("role", JsonPrimitive(message.role))
            put("content", JsonPrimitive(message.content))
            message.toolCallId?.let { put("toolCallId", JsonPrimitive(it)) }
            message.toolName?.let { put("toolName", JsonPrimitive(it)) }
            if (message.images.isNotEmpty()) {
                put("images", buildJsonArray { message.images.forEach { add(imageJson(it)) } })
            }
        }

    private fun imageJson(image: ToolImage): JsonObject =
        buildJsonObject {
            put("mimeType", JsonPrimitive(image.mimeType))
            put("base64", JsonPrimitive(Base64.encodeToString(image.bytes, Base64.NO_WRAP)))
        }

    /**
     * 把插件 `chat.stream` 的返回值解成 [AiResult]。
     *
     * 约定：`ok=true` 时读 `text` / `reasoning` / `toolCalls` / `usage` / `truncated`；
     * `ok=false` 时把 `error` 转成 [AiResult.Failed]。JSON 本身坏了也按失败处理。
     */
    fun decodeChatResult(
        raw: String,
        providerId: String,
    ): AiResult {
        val obj =
            runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull()
                ?: return AiResult.Failed("插件返回了无法解析的结果")
        val ok = obj["ok"]?.jsonPrimitive?.booleanOrNull ?: false
        if (!ok) {
            val message = obj["error"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: "插件调用失败"
            return AiResult.Failed(message)
        }
        val text = obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val reasoning = obj["reasoning"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        val toolCalls =
            (obj["toolCalls"] as? JsonArray)
                ?.mapNotNull { element ->
                    val call = element as? JsonObject ?: return@mapNotNull null
                    val name = call["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    AiToolCall(
                        id = call["id"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        name = name,
                        arguments = call["arguments"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    )
                }.orEmpty()
        val usageObj = obj["usage"] as? JsonObject
        val usage =
            if (usageObj == null) {
                AiTokenUsage.NONE
            } else {
                AiTokenUsage(
                    promptTokens = usageObj["promptTokens"]?.jsonPrimitive?.intOrNull ?: 0,
                    completionTokens = usageObj["completionTokens"]?.jsonPrimitive?.intOrNull ?: 0,
                    reasoningTokens = usageObj["reasoningTokens"]?.jsonPrimitive?.intOrNull ?: 0,
                    cachedTokens = usageObj["cachedTokens"]?.jsonPrimitive?.intOrNull ?: 0,
                )
            }
        val truncated = obj["truncated"]?.jsonPrimitive?.booleanOrNull ?: false
        return AiResult.Success(
            text = text,
            providerId = providerId,
            toolCalls = toolCalls,
            reasoning = reasoning,
            usage = usage,
            truncated = truncated,
        )
    }

    /** 插件 `models.fetch` 的返回：模型条目列表；失败返回 null 并给出原因 */
    fun decodeModels(raw: String): Pair<List<AiModelEntry>?, String?> {
        val obj =
            runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull()
                ?: return null to "插件返回了无法解析的模型列表"
        val ok = obj["ok"]?.jsonPrimitive?.booleanOrNull ?: false
        if (!ok) return null to (obj["error"]?.jsonPrimitive?.contentOrNull ?: "模型列表获取失败")
        val models =
            (obj["models"] as? JsonArray)
                ?.mapNotNull { element ->
                    val m = element as? JsonObject ?: return@mapNotNull null
                    val id = m["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    val efforts =
                        (m["supportedEfforts"] as? JsonArray)
                            ?.mapNotNull { it.jsonPrimitive.contentOrNull?.let(AiReasoningEffort::fromWire) }
                            .orEmpty()
                    AiModelEntry(
                        id = id,
                        displayName = m["displayName"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() },
                        supportedEfforts = efforts,
                        contextWindow = m["contextWindow"]?.jsonPrimitive?.intOrNull?.takeIf { it > 0 },
                        supportsVision = m["supportsVision"]?.jsonPrimitive?.booleanOrNull,
                    )
                }.orEmpty()
        return models to null
    }

    /** 插件 `auth.status` 的返回 */
    data class AuthStatus(
        val loggedIn: Boolean,
        val accountLabel: String?,
        val error: String? = null,
    )

    fun decodeAuthStatus(raw: String): AuthStatus {
        val obj =
            runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull()
                ?: return AuthStatus(loggedIn = false, accountLabel = null, error = "插件返回了无法解析的登录状态")
        val ok = obj["ok"]?.jsonPrimitive?.booleanOrNull ?: false
        if (!ok) return AuthStatus(false, null, obj["error"]?.jsonPrimitive?.contentOrNull ?: "登录状态读取失败")
        return AuthStatus(
            loggedIn = obj["loggedIn"]?.jsonPrimitive?.booleanOrNull ?: false,
            accountLabel = obj["accountLabel"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() },
        )
    }

    /** 插件账号池里的一条账号记录（由插件持有凭据，宿主只拿展示信息） */
    data class PluginAccount(
        val id: String,
        val label: String,
        val active: Boolean,
    )

    /**
     * 插件 `auth.accounts` 的返回：账号列表 + 当前生效账号 id。
     * 坏 JSON / ok=false 一律返回 (null, null)，让界面按空列表提示错误，不把异常抛进调用方。
     */
    fun decodeAccounts(raw: String): Pair<List<PluginAccount>?, String?> {
        val obj =
            runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return null to null
        val ok = obj["ok"]?.jsonPrimitive?.booleanOrNull ?: false
        if (!ok) return null to null
        val accounts =
            (obj["accounts"] as? JsonArray)
                ?.mapNotNull { element ->
                    val item = element as? JsonObject ?: return@mapNotNull null
                    val id = item["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    PluginAccount(
                        id = id,
                        label = item["label"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: id,
                        active = item["active"]?.jsonPrimitive?.booleanOrNull ?: false,
                    )
                }.orEmpty()
        val activeId = obj["activeId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        return accounts to activeId
    }

    /** 插件 `auth.begin` 的返回：设备码展示信息 */
    data class DeviceAuth(
        val userCode: String,
        val verificationUri: String,
        val verificationUriComplete: String,
        val expiresInSec: Int,
        val intervalSec: Int,
    )

    fun decodeDeviceAuth(raw: String): Pair<DeviceAuth?, String?> {
        val obj =
            runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull()
                ?: return null to "插件返回了无法解析的设备码"
        val ok = obj["ok"]?.jsonPrimitive?.booleanOrNull ?: false
        if (!ok) return null to (obj["error"]?.jsonPrimitive?.contentOrNull ?: "设备码申请失败")
        val userCode = obj["userCode"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null to "设备码响应缺少 userCode"
        val uri = obj["verificationUri"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null to "设备码响应缺少 verificationUri"
        return DeviceAuth(
            userCode = userCode,
            verificationUri = uri,
            verificationUriComplete = obj["verificationUriComplete"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: uri,
            expiresInSec = obj["expiresInSec"]?.jsonPrimitive?.intOrNull?.takeIf { it > 0 } ?: 600,
            intervalSec = obj["intervalSec"]?.jsonPrimitive?.intOrNull?.takeIf { it > 0 } ?: 5,
        ) to null
    }

    /** 插件 `auth.poll` 的返回：一次轮询的结果 */
    data class PollResult(
        val status: String,
        val error: String? = null,
        val accountLabel: String? = null,
    )

    fun decodePoll(raw: String): PollResult {
        val obj =
            runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull()
                ?: return PollResult("error", "插件返回了无法解析的轮询结果")
        val ok = obj["ok"]?.jsonPrimitive?.booleanOrNull ?: false
        if (!ok) return PollResult("error", obj["error"]?.jsonPrimitive?.contentOrNull ?: "轮询失败")
        return PollResult(
            status = obj["status"]?.jsonPrimitive?.contentOrNull ?: "error",
            error = obj["error"]?.jsonPrimitive?.contentOrNull,
            accountLabel = obj["accountLabel"]?.jsonPrimitive?.contentOrNull,
        )
    }
}
