package com.dhhxfggg.pjm.ui.viewmodel

import com.dhhxfggg.pjm.domain.ai.AiProviderStore
import com.dhhxfggg.pjm.domain.plugin.PjmPluginManager
import com.dhhxfggg.pjm.domain.plugin.PjmPluginProvider
import com.dhhxfggg.pjm.domain.plugin.PjmPluginWireCodec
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
                it.copy(pluginCredits = points, pluginCreditsError = error)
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
                    pluginAccountError = if (accounts == null) "账号列表读取失败" else null,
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
                state.update { it.copy(pluginAccountError = detail.ifBlank { "切换账号失败" }) }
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
                state.update { it.copy(pluginAccountError = detail.ifBlank { "移除账号失败" }) }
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

    /** 一次读取登录状态 + 账号池，统一写回状态 */
    private suspend fun loadAccountState(profileId: String) {
        val profile = providerStore.load().firstOrNull { it.id == profileId } ?: return
        val pluginId = profile.pluginId ?: return
        val provider = pluginManager.provider(pluginId)
        if (provider == null) {
            state.update {
                it.copy(pluginAuth = PjmPluginWireCodec.AuthStatus(false, null, pluginManager.lastError(pluginId) ?: "插件未启用或尚未加载"))
            }
            return
        }
        val status = provider.authStatus()
        val (accounts, activeId) = provider.accounts()
        state.update {
            it.copy(
                pluginAuth = status,
                pluginAccounts = accounts.orEmpty(),
                pluginActiveId = activeId ?: it.pluginActiveId,
                pluginAccountError = if (accounts == null) "账号列表读取失败" else null,
            )
        }
        // 积分是可选能力：只有已登录才查，失败不阻塞登录状态显示。
        if (status.loggedIn) {
            val (points, error) = provider.fetchCredits()
            state.update { it.copy(pluginCredits = points, pluginCreditsError = error) }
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
                            // 登录成功会新增/激活账号：同步账号池后再刷新模型
                            loadAccountState(profileId)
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

    /** 退出当前登录账号 */
    fun logout(profileId: String) {
        scope.launch {
            val profile = providerStore.load().firstOrNull { it.id == profileId } ?: return@launch
            val pluginId = profile.pluginId ?: return@launch
            pluginManager.provider(pluginId)?.logout()
            state.update { it.copy(pluginAuth = PjmPluginWireCodec.AuthStatus(false, null, null)) }
            loadAccountState(profileId)
        }
    }
}
