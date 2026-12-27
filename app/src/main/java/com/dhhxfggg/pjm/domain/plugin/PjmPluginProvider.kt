package com.dhhxfggg.pjm.domain.plugin

import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.AiAvailability
import com.dhhxfggg.pjm.domain.ai.AiCapabilities
import com.dhhxfggg.pjm.domain.ai.AiFailureMessages
import com.dhhxfggg.pjm.domain.ai.AiProvider
import com.dhhxfggg.pjm.domain.ai.AiProviderProfile
import com.dhhxfggg.pjm.domain.ai.AiProviderRegistry
import com.dhhxfggg.pjm.domain.ai.AiRequest
import com.dhhxfggg.pjm.domain.ai.AiResult
import com.dhhxfggg.pjm.domain.plugin.ipc.RemotePluginUiException
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.domain.util.UiText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import java.util.concurrent.atomic.AtomicReference

/**
 * 把通用插件桥接成宿主 [AiProvider]。
 *
 * 它只认协议方法名（`auth.status` / `models.fetch` / `chat.stream` / `chat.test`），
 * 不认任何具体厂商：换一个插件包，只要实现同一份协议就能接入。
 *
 * @property pluginId 插件 id（来自 manifest）
 * @property displayName 插件显示名
 * @property instance 已加载的插件实例（[PjmPlugin.call]）
 * @property host 宿主上下文（HTTP / 私有存储 / 日志）
 * @property profileLookup 按档案 id 取当前档案（决定模型与思考档位）
 */
class PjmPluginProvider(
    val pluginId: String,
    val displayName: String,
    private val instance: PjmPlugin,
    private val host: PjmPluginHost,
    private val callTimeoutOverrides: Map<String, Long> = emptyMap(),
    private val circuitCooldownMs: Long = PluginCallRunner.DEFAULT_COOLDOWN_MS,
    private val onTimeoutTripped: (() -> Unit)? = null,
    private val profileLookup: suspend () -> AiProviderProfile?,
) : AiProvider {
    override val id: String = AiProviderRegistry.PLUGIN_PROVIDER_PREFIX + pluginId

    /** 思考增量接收器：聊天轮次临时挂上，与 RemoteAiProvider 同口径 */
    @Volatile
    var reasoningSink: ((String) -> Unit)? = null

    /** 本插件实例专属的有界调用执行器：坏插件死循环不会耗尽宿主 Dispatchers.IO */
    private val callRunner = PluginCallRunner(name = pluginId, cooldownMs = circuitCooldownMs, onTripped = onTimeoutTripped)

    /** 是否已因连续超时触发熔断（管理器据此在下一次访问时重建实例） */
    val isCircuitOpen: Boolean get() = callRunner.isTripped

    /** 解析当前生效的插件档案（只认属于本插件的档案） */
    private suspend fun activeProfile(): AiProviderProfile? = profileLookup()?.takeIf { it.pluginId == pluginId }

    override suspend fun capabilities(): AiCapabilities =
        withContext(Dispatchers.IO) {
            val profile =
                activeProfile()
                    ?: return@withContext AiCapabilities(reason = AiFailureMessages.str(R.string.ai_err_plugin_service_disabled))
            if (profile.currentModelName.isBlank()) {
                return@withContext AiCapabilities(reason = AiFailureMessages.str(R.string.ai_err_plugin_no_model))
            }
            val status =
                try {
                    PjmPluginWireCodec.decodeAuthStatus(callPlugin(PjmPluginProtocol.PLUGIN_AUTH_STATUS, "{}"))
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: PluginCallRejectionException) {
                    return@withContext AiCapabilities(reason = rejectionText(e))
                } catch (e: Exception) {
                    return@withContext AiCapabilities(
                        reason = AiFailureMessages.template(R.string.ai_err_plugin_status_read_failed, AiFailureMessages.lit(e.message ?: e.javaClass.simpleName)),
                    )
                }
            // status.error：宿主兜底走资源，插件 error 原文原样透传（见 decodeAuthStatus）。
            if (status.error != null) {
                return@withContext AiCapabilities(reason = status.error)
            }
            if (!status.loggedIn) {
                return@withContext AiCapabilities(reason = AiFailureMessages.str(R.string.ai_err_plugin_not_logged_in))
            }
            AiCapabilities(availability = AiAvailability.REMOTE, providerId = id)
        }

    override suspend fun generate(
        request: AiRequest,
        toolsJson: String?,
    ): AiResult =
        withContext(Dispatchers.IO) {
            val profile = activeProfile() ?: return@withContext AiResult.Unavailable(AiFailureMessages.str(R.string.ai_err_plugin_service_disabled))
            val args = PjmPluginWireCodec.encodeChatArgs(profile.currentModelName, profile.currentModel?.reasoningEffort, request, toolsJson)
            try {
                PjmPluginWireCodec.decodeChatResult(callPlugin(PjmPluginProtocol.PLUGIN_CHAT, args), id)
            } catch (e: kotlinx.coroutines.CancellationException) {
                // 取消不是失败：转成 Failed 会让上层（ChatService.send）的取消回滚不执行，
                // 已落库的提问与工具回执残留。必须原样抛出。
                throw e
            } catch (e: Exception) {
                AiResult.Failed(exceptionText(e))
            }
        }

    override suspend fun generateStreaming(
        request: AiRequest,
        onDelta: (String) -> Unit,
        toolsJson: String?,
    ): AiResult =
        withContext(Dispatchers.IO) {
            val profile = activeProfile() ?: return@withContext AiResult.Unavailable(AiFailureMessages.str(R.string.ai_err_plugin_service_disabled))
            val args = PjmPluginWireCodec.encodeChatArgs(profile.currentModelName, profile.currentModel?.reasoningEffort, request, toolsJson)
            val sink = AtomicReference<(String) -> Unit>(onDelta)
            // tool_delta（Anthropic 的 input_json_delta）按 id 拼起来：最终结果里的 arguments 可能带着
            // start 帧的占位 `{}` 前缀或为空，有分片时以流式分片为准（见 fillArguments）。
            val argumentDeltas = java.util.concurrent.ConcurrentHashMap<String, StringBuilder>()
            // 每次调用注册独立的接收者句柄：并发调用互不覆盖，先结束者只撤掉自己的那一个。
            val registration =
                host.beginStream { eventJson ->
                    val forward = sink.get() ?: return@beginStream
                    val obj = runCatching { Json.parseToJsonElement(eventJson) as? JsonObject }.getOrNull() ?: return@beginStream
                    when (obj["type"]?.let { (it as? JsonPrimitive)?.contentOrNull }) {
                        "text" -> {
                            val text = obj["text"]?.let { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
                            if (text.isNotEmpty()) forward(text)
                        }
                        "tool_delta" -> {
                            val callId = obj["id"]?.let { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
                            val delta = obj["argumentsDelta"]?.let { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
                            if (callId.isNotEmpty() && delta.isNotEmpty()) {
                                argumentDeltas.computeIfAbsent(callId) { StringBuilder() }.append(delta)
                            }
                        }
                        "reasoning" -> {
                            val delta = obj["reasoning"]?.let { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
                            if (delta.isNotEmpty()) reasoningSink?.invoke(delta)
                        }
                        else -> Unit
                    }
                }
            try {
                fillArguments(PjmPluginWireCodec.decodeChatResult(callPlugin(PjmPluginProtocol.PLUGIN_CHAT, args), id), argumentDeltas)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                AiResult.Failed(exceptionText(e))
            } finally {
                // 先撤掉自己的转发再结束流：结束瞬间迟到的回调不会漏进这一轮，
                // 也不会动到其它并发调用的接收者。
                sink.set(null)
                host.endStream(registration)
            }
        }

    /** 取一次登录状态（给设置页用） */
    suspend fun authStatus(): PjmPluginWireCodec.AuthStatus =
        withContext(Dispatchers.IO) {
            try {
                PjmPluginWireCodec.decodeAuthStatus(callPlugin(PjmPluginProtocol.PLUGIN_AUTH_STATUS, "{}"))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                PjmPluginWireCodec.AuthStatus(false, null, exceptionText(e))
            }
        }

    /** 申请设备码（给设置页展示与轮询） */
    suspend fun beginDeviceAuth(): Pair<PjmPluginWireCodec.DeviceAuth?, UiText?> =
        withContext(Dispatchers.IO) {
            val raw =
                try {
                    callPlugin(PjmPluginProtocol.PLUGIN_AUTH_BEGIN, "{}")
                } catch (e: Exception) {
                    return@withContext null to throwableText(e)
                }
            PjmPluginWireCodec.decodeDeviceAuth(raw)
        }

    /** 轮询一次令牌 */
    suspend fun pollDeviceAuth(): PjmPluginWireCodec.PollResult =
        withContext(Dispatchers.IO) {
            val raw =
                try {
                    callPlugin(PjmPluginProtocol.PLUGIN_AUTH_POLL, "{}")
                } catch (e: Exception) {
                    return@withContext PjmPluginWireCodec.PollResult("error", throwableText(e))
                }
            PjmPluginWireCodec.decodePoll(raw)
        }

    /** 退出登录（清掉插件私有存储里的凭据） */
    suspend fun logout() {
        withContext(Dispatchers.IO) {
            runCatching { callPlugin(PjmPluginProtocol.PLUGIN_AUTH_LOGOUT, "{}") }
        }
    }

    /** 账号池：列出插件已登录的全部账号与当前生效账号 */
    suspend fun accounts(): Pair<List<PjmPluginWireCodec.PluginAccount>?, String?> =
        withContext(Dispatchers.IO) {
            val raw =
                try {
                    callPlugin(PjmPluginProtocol.PLUGIN_AUTH_ACCOUNTS, "{}")
                } catch (e: Exception) {
                    // 失败时 accounts 为 null，界面统一显示类型化的 plugin_ui_account_list_read_failed
                    return@withContext null to (e.message ?: e.javaClass.simpleName)
                }
            PjmPluginWireCodec.decodeAccounts(raw)
        }

    /** 账号池：切换当前生效账号（token 变化后由调用方刷新模型） */
    suspend fun selectAccount(id: String): Pair<Boolean, UiText?> =
        withContext(Dispatchers.IO) {
            val args = buildJsonObject { put("id", JsonPrimitive(id)) }.toString()
            val raw =
                try {
                    callPlugin(PjmPluginProtocol.PLUGIN_AUTH_SELECT, args)
                } catch (e: Exception) {
                    return@withContext false to throwableText(e)
                }
            val obj = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
            val ok = (obj?.get("ok") as? JsonPrimitive)?.content?.toBooleanStrictOrNull() ?: false
            val error = if (ok) null else (obj?.get("error") as? JsonPrimitive)?.contentOrNull?.let(AiFailureMessages::raw)
            ok to error
        }

    /** 账号池：移除一个账号；空 id 或失败都返回 false + 原因 */
    suspend fun removeAccount(id: String): Pair<Boolean, UiText?> =
        withContext(Dispatchers.IO) {
            if (id.isBlank()) return@withContext false to AiFailureMessages.str(R.string.plugin_ui_account_id_empty)
            val args = buildJsonObject { put("id", JsonPrimitive(id)) }.toString()
            val raw =
                try {
                    callPlugin(PjmPluginProtocol.PLUGIN_AUTH_REMOVE, args)
                } catch (e: Exception) {
                    return@withContext false to throwableText(e)
                }
            val obj = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
            val ok = (obj?.get("ok") as? JsonPrimitive)?.content?.toBooleanStrictOrNull() ?: false
            val error = if (ok) null else (obj?.get("error") as? JsonPrimitive)?.contentOrNull?.let(AiFailureMessages::raw)
            ok to error
        }

    /** 拉取模型目录 */
    suspend fun fetchModels(): Pair<List<com.dhhxfggg.pjm.domain.ai.AiModelEntry>?, UiText?> =
        withContext(Dispatchers.IO) {
            val raw =
                try {
                    callPlugin(PjmPluginProtocol.PLUGIN_MODELS_FETCH, "{}")
                } catch (e: Exception) {
                    return@withContext null to throwableText(e)
                }
            PjmPluginWireCodec.decodeModels(raw)
        }

    /** 拉取积分余额（可选能力；插件不支持时返回 null + 错误说明） */
    suspend fun fetchCredits(): Pair<Long?, UiText?> =
        withContext(Dispatchers.IO) {
            val raw =
                try {
                    callPlugin(PjmPluginProtocol.PLUGIN_CREDITS_FETCH, "{}")
                } catch (e: Exception) {
                    return@withContext null to throwableText(e)
                }
            val obj = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
            val ok = (obj?.get("ok") as? JsonPrimitive)?.content?.toBooleanStrictOrNull() ?: false
            if (!ok) {
                val error = (obj?.get("error") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                return@withContext null to (error?.let(AiFailureMessages::raw) ?: AiFailureMessages.str(R.string.plugin_ui_credits_unsupported))
            }
            val points = (obj?.get("points") as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
            if (points == null) null to AiFailureMessages.str(R.string.plugin_ui_credits_invalid_format) else points to null
        }

    /** 连通性自检 */
    suspend fun test(
        model: String,
        effort: String?,
    ): Pair<Boolean, UiText?> =
        withContext(Dispatchers.IO) {
            val args =
                buildJsonObject {
                    put("model", JsonPrimitive(model))
                    effort?.let { put("effort", JsonPrimitive(it)) }
                }.toString()
            val raw =
                try {
                    callPlugin(PjmPluginProtocol.PLUGIN_TEST, args)
                } catch (e: Exception) {
                    return@withContext false to throwableText(e)
                }
            val obj = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
            val ok = (obj?.get("ok") as? JsonPrimitive)?.content?.toBooleanStrictOrNull() ?: false
            val detail = (obj?.get(if (ok) "reply" else "error") as? JsonPrimitive)?.contentOrNull
            ok to detail?.let(AiFailureMessages::raw)
        }

    private suspend fun callPlugin(
        method: String,
        argsJson: String,
    ): String {
        val timeoutMs = callTimeoutOverrides[method] ?: defaultTimeoutFor(method)
        val result = callRunner.call(method, timeoutMs) { instance.call(method, argsJson) }
        return result.ifBlank { throw PluginEmptyResultException() }
    }

    private fun throwableText(e: Exception): UiText =
        if (e is RemotePluginUiException) {
            e.uiText
        } else if (e is PluginEmptyResultException) {
            AiFailureMessages.str(R.string.plugin_ui_empty_result)
        } else if (e is PluginCallRejectionException) {
            rejectionText(e)
        } else {
            AiFailureMessages.raw(e.message ?: e.javaClass.simpleName)
        }

    private fun exceptionText(e: Exception): UiText =
        when (e) {
            is RemotePluginUiException -> e.uiText
            is PluginEmptyResultException -> AiFailureMessages.str(R.string.plugin_ui_empty_result)
            is PluginCallRejectionException -> rejectionText(e)
            else -> AiFailureMessages.raw(e.message ?: e.javaClass.simpleName)
        }

    private fun rejectionText(e: PluginCallRejectionException): UiText =
        when (e) {
            is PluginCallTimeoutException -> AiFailureMessages.str(R.string.plugin_ui_call_timeout)
            is PluginCircuitOpenException -> AiFailureMessages.str(R.string.plugin_ui_call_circuit_open)
            is PluginBusyException -> AiFailureMessages.str(R.string.plugin_ui_call_busy)
        }

    private fun fillArguments(
        result: AiResult,
        deltas: Map<String, StringBuilder>,
    ): AiResult {
        if (result !is AiResult.Success || result.toolCalls.isEmpty()) return result
        val filled =
            result.toolCalls.map { call ->
                // 插件的 tool_delta 是 Anthropic 的 input_json_delta：start 帧里的占位 `{}` 不能被拼进
                // arguments（真实事故里得到 `{}{\"limit\":50}`，所有工具调用在 JSON 解析处失败）。
                // 有流式分片时以分片为准；没有分片才用最终结果里的 arguments；两者都没有时给合法空对象。
                val streamed = deltas[call.id]?.toString().orEmpty()
                when {
                    streamed.isNotBlank() -> call.copy(arguments = streamed)
                    call.arguments.isBlank() -> call.copy(arguments = "{}")
                    else -> call
                }
            }
        return result.copy(toolCalls = filled)
    }

    fun closeQuietly() {
        callRunner.close()
        // close() 在专用守护线程执行并用 Future.get 限时：坏插件 close() 死循环也不会拖住卸载流程
        runCatching {
            val executor =
                java.util.concurrent.Executors.newSingleThreadExecutor { r ->
                    Thread(r, "pjm-plugin-close-$pluginId").apply { isDaemon = true }
                }
            try {
                executor.submit { runCatching { instance.close() } }.get(CLOSE_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
            } finally {
                executor.shutdownNow()
            }
        }.onFailure { PjmLogger.w(TAG, "插件关闭失败：${it.message}") }
    }

    private companion object {
        const val TAG = "PjmPluginProvider"
        const val CLOSE_TIMEOUT_MS = 3_000L

        fun defaultTimeoutFor(method: String): Long = if (method == PjmPluginProtocol.PLUGIN_CHAT) 180_000L else 45_000L
    }
}

/** 插件调用返回空串：宿主自身原因，按当前语言给资源提示 */
internal class PluginEmptyResultException : IllegalStateException()
