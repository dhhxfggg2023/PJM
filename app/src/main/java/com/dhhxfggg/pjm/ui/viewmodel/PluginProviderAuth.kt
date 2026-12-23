package com.dhhxfggg.pjm.ui.viewmodel

import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.AiProviderStore
import com.dhhxfggg.pjm.domain.plugin.PjmPluginManager
import com.dhhxfggg.pjm.domain.plugin.PjmPluginProvider
import com.dhhxfggg.pjm.domain.plugin.PjmPluginWireCodec
import com.dhhxfggg.pjm.domain.util.UiText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 插件档案的账号协作者：查询状态与账号池、设备码授权轮询、切换/移除账号、退出登录。
 *
 * 从 [AiProvidersViewModel] 拆出，保持 ViewModel 只做页面编排。
 * 所有状态通过回调写回 ViewModel 的 `UiState`，这里不持有界面状态。
 * 错误统一写成 [UiText]：宿主自己的原因走资源 id，插件返回的原文原样透传（DynamicString）。
 */
internal class PluginProviderAuth(
    private val scope: CoroutineScope,
    private val providerStore: AiProviderStore,
    private val pluginManager: PjmPluginManager,
    private val state: MutableStateFlow<AiProvidersUiState>,
    private val onModelsChanged: suspend (profileId: String) -> Unit,
) {
    private var pollJob: Job? = null

    /** 查询登录状态与账号池（一起读，界面不会看到两者不同步） */
    fun refresh(profileId: String) {
        scope.launch { loadAccountState(profileId) }
    }

    /** 查询积分余额（可选能力；不支持时只写错误，不展示积分行） */
    fun refreshCredits(profileId: String) {
        scope.launch {
            val provider = providerFor(profileId) ?: return@launch
            val (points, error) = provider.fetchCredits()
            state.update {
                it.copy(
                    pluginCredits = points,
                    pluginCreditsError = creditsFailure(points, error),
                )
            }
        }
    }

    /** 只刷新账号池（切换/移除后调用） */
    fun refreshAccounts(profileId: String) {
        scope.launch {
            val provider = providerFor(profileId) ?: return@launch
            val (accounts, activeId) = provider.accounts()
            state.update {
                it.copy(
                    pluginAccounts = accounts.orEmpty(),
                    pluginActiveId = activeId ?: it.pluginActiveId,
                    pluginAccountError = if (accounts == null) UiText.StringResource(R.string.plugin_ui_account_list_read_failed) else null,
                )
            }
        }
    }

    /** 切换当前生效账号；成功后刷新状态与账号池，并刷新模型（token 变了） */
    fun selectAccount(
        profileId: String,
        id: String,
    ) {
        scope.launch {
            val provider = providerFor(profileId) ?: return@launch
            val (ok, detail) = provider.selectAccount(id)
            if (!ok) {
                state.update {
                    it.copy(pluginAccountError = detail ?: UiText.StringResource(R.string.plugin_ui_switch_account_failed))
                }
                return@launch
            }
            state.update { it.copy(pluginActiveId = id, pluginAccountError = null) }
            loadAccountState(profileId)
            onModelsChanged(profileId)
        }
    }

    /** 移除一个账号；成功后重新读取账号池与登录状态 */
    fun removeAccount(
        profileId: String,
        id: String,
    ) {
        scope.launch {
            val provider = providerFor(profileId) ?: return@launch
            val (ok, detail) = provider.removeAccount(id)
            if (!ok) {
                state.update {
                    it.copy(pluginAccountError = detail ?: UiText.StringResource(R.string.plugin_ui_remove_account_failed))
                }
                return@launch
            }
            state.update { it.copy(pluginAccountError = null) }
            loadAccountState(profileId)
        }
    }

    /** 按档案 id 解析插件 provider */
    private suspend fun providerFor(profileId: String): PjmPluginProvider? {
        val pluginId = providerStore.load().firstOrNull { it.id == profileId }?.pluginId ?: return null
        return pluginManager.provider(pluginId)
    }

    /** 插件未加载时的登录状态与错误：manager 已存好类型化原因（宿主原因走资源），这里只做兜底 */
    private fun unloadedAuth(pluginId: String): Pair<PjmPluginWireCodec.AuthStatus, UiText> {
        val fallback = R.string.plugin_ui_plugin_disabled_or_unloaded
        val error = pluginManager.lastError(pluginId) ?: UiText.StringResource(fallback)
        return PjmPluginWireCodec.AuthStatus(false, null, null) to error
    }

    /** 积分查询结果：拿到点数不写错误；失败时优先用上游原因，否则给积分查询失败兜底 */
    private fun creditsFailure(
        points: Long?,
        error: UiText?,
    ): UiText? =
        when {
            points != null -> null
            else -> error ?: UiText.StringResource(R.string.plugin_ui_credits_fetch_failed)
        }

    /** 一次读取登录状态 + 账号池，统一写回状态 */
    private suspend fun loadAccountState(profileId: String) {
        val profile = providerStore.load().firstOrNull { it.id == profileId } ?: return
        val pluginId = profile.pluginId ?: return
        val provider = pluginManager.provider(pluginId)
        if (provider == null) {
            val (auth, authError) = unloadedAuth(pluginId)
            state.update { it.copy(pluginAuth = auth, pluginAuthError = authError) }
            return
        }
        val status = provider.authStatus()
        val authError = status.error
        val (accounts, activeId) = provider.accounts()
        state.update {
            it.copy(
                pluginAuth = status,
                pluginAuthError = authError,
                pluginAccounts = accounts.orEmpty(),
                pluginActiveId = activeId ?: it.pluginActiveId,
                pluginAccountError = if (accounts == null) UiText.StringResource(R.string.plugin_ui_account_list_read_failed) else null,
            )
        }
        // 积分是可选能力：只有已登录才查，失败不阻塞登录状态显示。
        if (status.loggedIn) {
            val (points, error) = provider.fetchCredits()
            state.update {
                it.copy(pluginCredits = points, pluginCreditsError = creditsFailure(points, error))
            }
        } else {
            state.update { it.copy(pluginCredits = null, pluginCreditsError = null) }
        }
    }

    /** 开始设备码登录：申请设备码并轮询到成功 / 过期 / 取消 */
    fun begin(profileId: String) {
        pollJob?.cancel()
        pollJob =
            scope.launch {
                val profile = providerStore.load().firstOrNull { it.id == profileId } ?: return@launch
                val pluginId = profile.pluginId ?: return@launch
                val provider = pluginManager.provider(pluginId)
                if (provider == null) {
                    val (auth, authError) = unloadedAuth(pluginId)
                    state.update { it.copy(pluginAuth = auth, pluginAuthError = authError) }
                    return@launch
                }
                state.update { it.copy(pluginAuth = PjmPluginWireCodec.AuthStatus(false, null, null), pluginAuthError = null) }
                val (auth, error) = provider.beginDeviceAuth()
                if (auth == null) {
                    state.update {
                        it.copy(
                            pluginAuth = PjmPluginWireCodec.AuthStatus(false, null, null),
                            pluginAuthError = error ?: UiText.StringResource(R.string.plugin_ui_device_code_request_failed),
                        )
                    }
                    return@launch
                }
                state.update { it.copy(pendingDeviceAuth = auth) }
                var intervalMs = auth.intervalSec.coerceAtLeast(1) * 1000L
                val deadline = System.currentTimeMillis() + auth.expiresInSec.coerceAtLeast(1) * 1000L
                while (isActive && System.currentTimeMillis() < deadline) {
                    delay(intervalMs)
                    val poll = provider.pollDeviceAuth()
                    when (poll.status) {
                        "pending" -> Unit
                        "slow_down" -> intervalMs += 5_000L
                        "success" -> {
                            state.update { it.copy(pendingDeviceAuth = null, pluginAuth = PjmPluginWireCodec.AuthStatus(true, poll.accountLabel, null), pluginAuthError = null) }
                            // 登录成功会新增/激活账号：同步账号池后再刷新模型
                            loadAccountState(profileId)
                            onModelsChanged(profileId)
                            return@launch
                        }
                        else -> {
                            state.update {
                                it.copy(
                                    pendingDeviceAuth = null,
                                    pluginAuth = PjmPluginWireCodec.AuthStatus(false, null, null),
                                    pluginAuthError = pollError(poll),
                                )
                            }
                            return@launch
                        }
                    }
                }
                state.update {
                    it.copy(
                        pendingDeviceAuth = null,
                        pluginAuth = PjmPluginWireCodec.AuthStatus(false, null, null),
                        pluginAuthError = UiText.StringResource(R.string.plugin_ui_device_code_expired),
                    )
                }
            }
    }

    /** 轮询失败：有 error 时用它（宿主原因已是资源，插件原文是 DynamicString）；否则按协议 status 给宿主兜底 */
    private fun pollError(poll: PjmPluginWireCodec.PollResult): UiText =
        poll.error ?: UiText.StringResource(
            when (poll.status) {
                "expired" -> R.string.plugin_ui_device_code_expired
                "denied", "access_denied" -> R.string.plugin_ui_device_code_denied
                "error" -> R.string.plugin_ui_device_code_poll_failed
                else -> R.string.plugin_ui_device_code_poll_unknown
            },
        )

    /** 取消进行中的设备码登录 */
    fun cancel() {
        pollJob?.cancel()
        pollJob = null
        state.update { it.copy(pendingDeviceAuth = null) }
    }

    /** 退出当前登录账号 */
    fun logout(profileId: String) {
        scope.launch {
            val profile = providerStore.load().firstOrNull { it.id == profileId } ?: return@launch
            val pluginId = profile.pluginId ?: return@launch
            pluginManager.provider(pluginId)?.logout()
            state.update { it.copy(pluginAuth = PjmPluginWireCodec.AuthStatus(false, null, null), pluginAuthError = null) }
            loadAccountState(profileId)
        }
    }
}
