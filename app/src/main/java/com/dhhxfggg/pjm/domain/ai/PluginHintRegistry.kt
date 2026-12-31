package com.dhhxfggg.pjm.domain.ai

import com.dhhxfggg.pjm.domain.sandbox.SandboxPlugin

/**
 * 已安装插件的只读快照，供请求装配按用户输入做 URL 匹配提示。
 * 由启动装配与插件安装/卸载后刷新；不持有任何凭据或源码。
 */
object PluginHintRegistry {
    @Volatile
    private var cached: List<SandboxPlugin> = emptyList()

    fun update(plugins: List<SandboxPlugin>) {
        cached = plugins
    }

    fun current(): List<SandboxPlugin> = cached
}
