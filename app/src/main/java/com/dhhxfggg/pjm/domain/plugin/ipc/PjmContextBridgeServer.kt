package com.dhhxfggg.pjm.domain.plugin.ipc

import android.os.IBinder
import com.dhhxfggg.pjm.domain.plugin.PjmPluginHost
import com.dhhxfggg.pjm.domain.plugin.PjmStreamSink
import com.dhhxfggg.pjm.domain.plugin.ipc.RemoteIpcPayload.ArgsSource
import com.dhhxfggg.pjm.domain.plugin.ipc.RemoteIpcPayload.ResultReader

/**
 * 运行在主进程内的 [IPjmContextBridge] 服务端：把远端 `:plugin` 进程的上下文请求
 * 委托给主进程真实的 [PjmPluginHost]，因此 allowHosts、HTTPS、私有存储、日志与流回调
 * 规则与进程内插件完全一致。
 */
class PjmContextBridgeServer(
    private val host: PjmPluginHost,
    private val argsSource: () -> ArgsSource? = { null },
    private val resultReader: ResultReader? = null,
) : IPjmContextBridge.Stub() {
    override fun pluginId(): String = host.pluginId()

    override fun httpRequest(requestJson: String): String = host.httpRequest(requestJson)

    override fun httpStream(
        requestJson: String,
        sseListenerBinder: IBinder?,
    ): String {
        val listener = sseListenerBinder?.let { IPjmSseListener.Stub.asInterface(it) }
        val sink =
            object : PjmStreamSink {
                override fun onEvent(
                    eventName: String,
                    dataJson: String,
                ): String = listener?.onEvent(eventName, dataJson) ?: """{"ok":false,"done":true}"""
            }
        return host.httpStream(requestJson, sink)
    }

    override fun storeGet(key: String): String? = host.storeGet(key)

    override fun storePut(
        key: String,
        value: String,
    ): Boolean = host.storePut(key, value)

    override fun storeRemove(key: String) {
        host.storeRemove(key)
    }

    override fun log(
        level: String,
        message: String,
    ) {
        host.log(level, message)
    }

    override fun emit(eventJson: String): String = host.emit(eventJson)

    override fun readArgsChunk(
        offset: Int,
        maxChars: Int,
    ): String = argsSource()?.readChunk(offset, maxChars) ?: ""

    override fun releaseResult(token: String) {
        resultReader?.releaseResult(token)
    }
}
