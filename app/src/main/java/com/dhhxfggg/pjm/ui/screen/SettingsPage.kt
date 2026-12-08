package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import com.composables.icons.lucide.*
import com.dhhxfggg.pjm.domain.ai.AiProviderStore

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
}

internal enum class SettingsPage {
    Appearance,
    Ingestion,
    Bilibili,
    Discovery,
    BottomTabs,
    AppsTakeover,
    Audio,
    Transfer,
    Ai,
    AiProviders,
    AiPersonas,
    Maintenance,
}
