package com.dhhxfggg.pjm.ui.viewmodel

import com.dhhxfggg.pjm.domain.ai.AiProviderStore
import com.dhhxfggg.pjm.domain.plugin.PjmPluginManager
import com.dhhxfggg.pjm.domain.plugin.PjmPluginWireCodec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 插件档案的账号登录协作者：查询状态、设备码授权轮询、退出登录。
 *
 * 从 [AiProvidersViewModel] 拆出，保持 ViewModel 只做页面编排。
 * 所有状态通过回调写回 ViewModel 的 `UiState`，这里不持有界面状态。
 */
internal class PluginProviderAuth(
    private val scope: CoroutineScope,
    private val providerStore: AiProviderStore,
    private val pluginManager: PjmPluginManager,
    private val state: MutableStateFlow<AiProvidersUiState>,
    private val onModelsChanged: suspend (profileId: String) -> Unit,
) {
    private var pollJob: Job? = null

    /** 查询当前登录状态 */
    fun refresh(profileId: String) {
        scope.launch {
            val profile = providerStore.load().firstOrNull { it.id == profileId } ?: return@launch
            val pluginId = profile.pluginId ?: return@launch
            val provider = pluginManager.provider(pluginId)
            val status =
                if (provider == null) {
                    PjmPluginWireCodec.AuthStatus(false, null, pluginManager.lastError(pluginId) ?: "插件未启用或尚未加载")
                } else {
                    provider.authStatus()
                }
            state.update { it.copy(pluginAuth = status) }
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
                    state.update {
                        it.copy(pluginAuth = PjmPluginWireCodec.AuthStatus(false, null, pluginManager.lastError(pluginId) ?: "插件未启用或尚未加载"))
                    }
                    return@launch
                }
                state.update { it.copy(pluginAuth = PjmPluginWireCodec.AuthStatus(false, null, null)) }
                val (auth, error) = provider.beginDeviceAuth()
                if (auth == null) {
                    state.update { it.copy(pluginAuth = PjmPluginWireCodec.AuthStatus(false, null, error ?: "设备码申请失败")) }
                    return@launch
                }
                state.update { it.copy(pluginAuth = PjmPluginWireCodec.AuthStatus(false, null, null), pendingDeviceAuth = auth) }
                var intervalMs = auth.intervalSec.coerceAtLeast(1) * 1000L
                val deadline = System.currentTimeMillis() + auth.expiresInSec.coerceAtLeast(1) * 1000L
                while (isActive && System.currentTimeMillis() < deadline) {
                    delay(intervalMs)
                    val poll = provider.pollDeviceAuth()
                    when (poll.status) {
                        "pending" -> Unit
                        "slow_down" -> intervalMs += 5_000L
                        "success" -> {
                            state.update { it.copy(pendingDeviceAuth = null, pluginAuth = PjmPluginWireCodec.AuthStatus(true, poll.accountLabel, null)) }
                            onModelsChanged(profileId)
                            return@launch
                        }
                        else -> {
                            state.update {
                                it.copy(pendingDeviceAuth = null, pluginAuth = PjmPluginWireCodec.AuthStatus(false, null, poll.error ?: poll.status))
                            }
                            return@launch
                        }
                    }
                }
                state.update { it.copy(pendingDeviceAuth = null, pluginAuth = PjmPluginWireCodec.AuthStatus(false, null, "设备码已过期，请重新开始登录")) }
            }
    }

    /** 取消进行中的设备码登录 */
    fun cancel() {
        pollJob?.cancel()
        pollJob = null
        state.update { it.copy(pendingDeviceAuth = null) }
    }

    /** 退出插件登录 */
    fun logout(profileId: String) {
        scope.launch {
            val profile = providerStore.load().firstOrNull { it.id == profileId } ?: return@launch
            val pluginId = profile.pluginId ?: return@launch
            pluginManager.provider(pluginId)?.logout()
            state.update { it.copy(pluginAuth = PjmPluginWireCodec.AuthStatus(false, null, null)) }
        }
    }
}
