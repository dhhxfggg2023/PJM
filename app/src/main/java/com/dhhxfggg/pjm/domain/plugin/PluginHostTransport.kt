package com.dhhxfggg.pjm.domain.plugin

/**
 * [PjmPluginHost] 的传输抽象：生产实现走 [PluginHttpBridge]（OkHttp），
 * 单测可注入纯 JVM 假实现，从而在不依赖 Android 网络栈的情况下验证
 * 宿主↔插件协议（流式增量、工具参数拼接、错误透传）。
 */
interface PluginHostTransport {
    fun request(
        request: PluginHttpRequest,
        allowHosts: Set<String>,
    ): PluginHttpResponse

    fun stream(
        request: PluginHttpRequest,
        allowHosts: Set<String>,
        onEvent: (eventName: String, data: String) -> Boolean,
    ): PluginStreamResult
}

internal class OkHttpPluginTransport(
    private val bridge: PluginHttpBridge,
) : PluginHostTransport {
    override fun request(
        request: PluginHttpRequest,
        allowHosts: Set<String>,
    ): PluginHttpResponse = bridge.execute(request, allowHosts)

    override fun stream(
        request: PluginHttpRequest,
        allowHosts: Set<String>,
        onEvent: (eventName: String, data: String) -> Boolean,
    ): PluginStreamResult = bridge.executeStream(request, allowHosts, onEvent)
}
