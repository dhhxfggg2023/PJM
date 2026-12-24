package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import com.composables.icons.lucide.*
import com.dhhxfggg.pjm.domain.ai.AiProviderStore
import com.dhhxfggg.pjm.domain.plugin.PjmPluginManager

// 设置页的页面标识与单例入口。
//
// [SettingsPage] 是二级页面的唯一标识，标题、返回层级与内容分发都以它为准；
// 新增二级页时这三处必须同时覆盖，漏一处就会得到「点进去标题是上一个页面的」。

/**
 * 设置页需要的**非组件**单例入口。
 *
 * 为什么要走 EntryPoint 而不是直接 new：
 * [com.dhhxfggg.pjm.domain.ai.AiProviderStore] 持有一个 DataStore 实例，
 * 而 DataStore 对同一文件只允许一个活跃实例 ——
 * 自己 new 一个会造出第二个，当场抛
 * `There are multiple DataStores active for the same file`。
 * 所以必须拿到 Hilt 持有的那一个。
 */
@dagger.hilt.EntryPoint
@dagger.hilt.InstallIn(dagger.hilt.components.SingletonComponent::class)
internal interface SettingsAppEntryPoint {
    fun aiProviderStore(): AiProviderStore

    fun chatContextBudgetStore(): com.dhhxfggg.pjm.domain.ai.ChatContextBudgetStore

    fun pjmPluginManager(): PjmPluginManager
}

internal enum class SettingsPage {
    Appearance,
    Ingestion,
    Bilibili,
    Discovery,
    BottomTabs,
    AppsTakeover,
    Audio,
    Equalizer,
    Transfer,
    Ai,
    AiProviders,
    AiPersonas,
    AiMemory,
    AiEmbedding,
    AiTasks,
    AiSearch,
    AiPermissions,
    AiContextBudget,
    Plugins,
    AiMemoryList,
    AiKnowledgeList,
    Maintenance,
    FullBackup,
    FileAccessPermissions,
}

/**
 * 二级页面在设置页里的层级：列表是 0，从列表点进去的页是 1，
 * 页里再点进去的是 2，记忆/资料管理这种第三层是 3。
 *
 * ### 为什么层级要集中定义
 * 预测性返回的动效必须知道「这一页的**下面**是哪一页」：拖到一半时滑进来的那一层，
 * 应该正好是这一页的父页面。原来下层写死成设置列表，于是从「模型服务」拖返回时，
 * 冒出来的是设置首页 —— 上层往右、下层往左，同一屏里两个方向都在动，
 * 看着就像整个界面在左右乱滑。
 *
 * 层级与父页面必须是同一份事实的两种读法（[settingsPageDepth] 与 [settingsPageParent]
 * 由同一条 `when` 决定），所以两者放在一起，改一个就要改另一个。
 */
internal fun settingsPageDepth(page: SettingsPage?): Int =
    when (page) {
        null -> 0
        // 第二层：AI 助手 → 模型/人格/记忆/向量/后台任务/搜索/授权，
        // 以及音频播放 → 均衡器
        SettingsPage.AiProviders,
        SettingsPage.AiPersonas,
        SettingsPage.AiMemory,
        SettingsPage.AiEmbedding,
        SettingsPage.AiTasks,
        SettingsPage.AiSearch,
        SettingsPage.AiPermissions,
        SettingsPage.AiContextBudget,
        SettingsPage.Plugins,
        SettingsPage.Equalizer,
        -> 2
        // 第三层：记忆与知识 → 记忆列表 / 资料列表
        SettingsPage.AiMemoryList, SettingsPage.AiKnowledgeList -> 3
        else -> 1
    }

/**
 * [page] 下面那一层页面；null = 它的下层就是设置列表。
 *
 * 与 [settingsPageDepth] 必须一致：父页面的层级恰好比它小 1
 * （单测 `SettingsPageDepthTest` 守着这一条）。
 */
internal fun settingsPageParent(page: SettingsPage): SettingsPage? =
    when (page) {
        SettingsPage.AiProviders,
        SettingsPage.AiPersonas,
        SettingsPage.AiMemory,
        SettingsPage.AiEmbedding,
        SettingsPage.AiTasks,
        SettingsPage.AiSearch,
        SettingsPage.AiPermissions,
        SettingsPage.AiContextBudget,
        SettingsPage.Plugins,
        -> SettingsPage.Ai
        SettingsPage.AiMemoryList, SettingsPage.AiKnowledgeList -> SettingsPage.AiMemory
        SettingsPage.Equalizer -> SettingsPage.Audio
        else -> null
    }
