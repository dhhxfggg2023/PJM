package com.dhhxfggg.pjm.domain.plugin.ipc

import com.dhhxfggg.pjm.domain.plugin.PjmPluginContext
import com.dhhxfggg.pjm.domain.plugin.PjmStreamSink
import java.util.Collections
import java.util.WeakHashMap

/**
 * 运行在 `:plugin` 进程内的 [PjmPluginContext] 客户端代理：
 * 插件实例调用的 `context.*` 全部经 Binder 回到主进程的 [PjmContextBridgeServer]。
 */
class RemotePjmPluginContext(
    private val bridge: IPjmContextBridge,
) : PjmPluginContext {
    private val listeners = Collections.synchronizedMap(WeakHashMap<IPjmSseListener, PjmStreamSink>())

    override fun pluginId(): String = bridge.pluginId()

    override fun httpRequest(requestJson: String): String = bridge.httpRequest(requestJson)

    override fun httpStream(
        requestJson: String,
        sink: PjmStreamSink,
    ): String {
        val listener =
            object : IPjmSseListener.Stub() {
                override fun onEvent(
                    eventName: String,
                    dataJson: String,
                ): String = sink.onEvent(eventName, dataJson)
            }
        // 在请求期间强引用 listener，避免远端调完前被 GC
        activeListeners[sink] = listener
        return try {
            bridge.httpStream(requestJson, listener)
        } finally {
            activeListeners.remove(sink)
        }
    }

    override fun storeGet(key: String): String? = bridge.storeGet(key)

    override fun storePut(
        key: String,
        value: String,
    ): Boolean = bridge.storePut(key, value)

    override fun storeRemove(key: String) {
        bridge.storeRemove(key)
    }

    override fun log(
        level: String,
        message: String,
    ) {
        bridge.log(level, message)
    }

    override fun emit(eventJson: String): String = bridge.emit(eventJson)

    companion object {
        private val activeListeners = Collections.synchronizedMap(WeakHashMap<PjmStreamSink, IPjmSseListener>())
    }
}
