package com.dhhxfggg.pjm.domain.plugin

import android.util.Base64
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.AiFailureMessages
import com.dhhxfggg.pjm.domain.ai.AiMessage
import com.dhhxfggg.pjm.domain.ai.AiModelEntry
import com.dhhxfggg.pjm.domain.ai.AiReasoningEffort
import com.dhhxfggg.pjm.domain.ai.AiRequest
import com.dhhxfggg.pjm.domain.ai.AiResult
import com.dhhxfggg.pjm.domain.ai.AiTokenUsage
import com.dhhxfggg.pjm.domain.ai.AiToolCall
import com.dhhxfggg.pjm.domain.ai.ToolImage
import com.dhhxfggg.pjm.domain.util.UiText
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
                ?: return AiResult.Failed(AiFailureMessages.str(R.string.ai_err_plugin_unparsable_result))
        val ok = obj["ok"]?.jsonPrimitive?.booleanOrNull ?: false
        if (!ok) {
            // 插件返回的 error 是外部原文：原样透传；没给原文时才用宿主自己的兜底文案。
            val message = obj["error"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            return AiResult.Failed(
                if (message != null) AiFailureMessages.raw(message) else AiFailureMessages.str(R.string.ai_err_plugin_call_failed),
            )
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

    /** 插件 `models.fetch` 的返回：模型条目列表；失败返回 null 并给出原因（宿主兜底走资源，插件 error 原文透传） */
    fun decodeModels(raw: String): Pair<List<AiModelEntry>?, UiText?> {
        val obj =
            runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull()
                ?: return null to AiFailureMessages.str(R.string.plugin_ui_models_unparsable)
        val ok = obj["ok"]?.jsonPrimitive?.booleanOrNull ?: false
        if (!ok) {
            val msg = obj["error"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            return null to (msg?.let(AiFailureMessages::raw) ?: AiFailureMessages.str(R.string.plugin_ui_models_fetch_failed))
        }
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
        val error: UiText? = null,
    )

    fun decodeAuthStatus(raw: String): AuthStatus {
        val obj =
            runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull()
                ?: return AuthStatus(loggedIn = false, accountLabel = null, error = AiFailureMessages.str(R.string.ai_err_plugin_bad_auth_status))
        val ok = obj["ok"]?.jsonPrimitive?.booleanOrNull ?: false
        if (!ok) {
            val msg = obj["error"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            return AuthStatus(false, null, msg?.let(AiFailureMessages::raw) ?: AiFailureMessages.str(R.string.ai_err_plugin_auth_status_failed))
        }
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

    fun decodeDeviceAuth(raw: String): Pair<DeviceAuth?, UiText?> {
        val obj =
            runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull()
                ?: return null to AiFailureMessages.str(R.string.plugin_ui_device_code_unparsable)
        val ok = obj["ok"]?.jsonPrimitive?.booleanOrNull ?: false
        if (!ok) {
            val msg = obj["error"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            return null to (msg?.let(AiFailureMessages::raw) ?: AiFailureMessages.str(R.string.plugin_ui_device_code_request_failed))
        }
        val userCode = obj["userCode"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null to AiFailureMessages.str(R.string.plugin_ui_device_code_missing_user_code)
        val uri = obj["verificationUri"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null to AiFailureMessages.str(R.string.plugin_ui_device_code_missing_verification_uri)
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
        val error: UiText? = null,
        val accountLabel: String? = null,
    )

    fun decodePoll(raw: String): PollResult {
        val obj =
            runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull()
                ?: return PollResult("error", AiFailureMessages.str(R.string.plugin_ui_poll_result_unparsable))
        val ok = obj["ok"]?.jsonPrimitive?.booleanOrNull ?: false
        if (!ok) {
            val msg = obj["error"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            return PollResult("error", msg?.let(AiFailureMessages::raw) ?: AiFailureMessages.str(R.string.plugin_ui_device_code_poll_failed))
        }
        return PollResult(
            status = obj["status"]?.jsonPrimitive?.contentOrNull ?: "error",
            error = obj["error"]?.jsonPrimitive?.contentOrNull?.let(AiFailureMessages::raw),
            accountLabel = obj["accountLabel"]?.jsonPrimitive?.contentOrNull,
        )
    }
}
