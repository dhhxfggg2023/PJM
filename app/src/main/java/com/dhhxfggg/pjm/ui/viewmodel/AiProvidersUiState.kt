package com.dhhxfggg.pjm.ui.viewmodel

import com.dhhxfggg.pjm.domain.ai.AiBalanceQuery
import com.dhhxfggg.pjm.domain.ai.AiProviderProfile
import com.dhhxfggg.pjm.domain.ai.AiProviderTester
import com.dhhxfggg.pjm.domain.ai.ModelFetchResult
import com.dhhxfggg.pjm.domain.plugin.PjmPluginWireCodec
import com.dhhxfggg.pjm.domain.util.UiText

/** 模型服务页的界面状态（从 [AiProvidersViewModel] 拆出，便于控制文件规模）。 */
data class AiProvidersUiState(
    /** 全部档案 */
    val profiles: List<AiProviderProfile> = emptyList(),
    /** 当前选中的档案 id */
    val activeId: String? = null,
    /** 每个档案是否已保存 Key */
    val hasKeyOf: Map<String, Boolean> = emptyMap(),
    /** 正在识别模型的档案 id */
    val detectingFor: String? = null,
    /** 最近一次识别的失败原因与对应档案；别的档案不应显示这次失败 */
    val detectFailure: ModelFetchResult? = null,
    val detectFailureFor: String? = null,
    /** 正在自检的档案 id */
    val testingId: String? = null,
    /** 自检结果 */
    val testResult: AiProviderTester.TestResult? = null,
    /** 各档案的余额查询结果；键是档案 id，null 值表示查过但拿不到 */
    val balanceOf: Map<String, AiBalanceQuery.Balance> = emptyMap(),
    /** 正在查余额的档案 id */
    val balanceLoadingFor: String? = null,
    /** 是否已读完 */
    val loaded: Boolean = false,
    /** 插件档案的登录状态 */
    val pluginAuth: PjmPluginWireCodec.AuthStatus = PjmPluginWireCodec.AuthStatus(false, null, null),
    /** 插件账号池；null 列表表示读取失败（错误原因见 pluginAccountError） */
    val pluginAccounts: List<PjmPluginWireCodec.PluginAccount> = emptyList(),
    val pluginActiveId: String? = null,
    /** 账号池读取/切换/移除失败原因（类型化：宿主文案走资源，插件原文透传） */
    val pluginAccountError: UiText? = null,
    /** 登录状态查询/设备码授权失败原因；独立成字段，不再塞进 auth.error 直接展示 */
    val pluginAuthError: UiText? = null,
    /** 插件积分余额（点数）；null = 未查询或插件不支持 */
    val pluginCredits: Long? = null,
    /** 积分查询失败原因；null = 成功或没查过 */
    val pluginCreditsError: UiText? = null,
    /** 正在等待用户授权的设备码信息；null = 没有进行中的登录 */
    val pendingDeviceAuth: PjmPluginWireCodec.DeviceAuth? = null,
) {
    /** 当前生效的档案 */
    val activeProfile: AiProviderProfile? get() = profiles.firstOrNull { it.id == activeId }

    /** 按 id 找档案 */
    fun profileOf(id: String): AiProviderProfile? = profiles.firstOrNull { it.id == id }
}
