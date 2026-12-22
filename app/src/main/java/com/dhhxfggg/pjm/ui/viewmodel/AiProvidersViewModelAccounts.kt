package com.dhhxfggg.pjm.ui.viewmodel

/**
 * [AiProvidersViewModel] 的账号池入口：保持 ViewModel 文件不越 500 行阈值。
 */
internal fun AiProvidersViewModel.selectPluginAccount(
    profileId: String,
    id: String,
) = pluginAuth.selectAccount(profileId, id)

internal fun AiProvidersViewModel.removePluginAccount(
    profileId: String,
    id: String,
) = pluginAuth.removeAccount(profileId, id)

internal fun AiProvidersViewModel.refreshPluginCredits(profileId: String) = pluginAuth.refreshCredits(profileId)
