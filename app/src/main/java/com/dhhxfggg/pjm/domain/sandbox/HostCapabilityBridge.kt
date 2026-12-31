package com.dhhxfggg.pjm.domain.sandbox

import androidx.annotation.Keep
import com.dhhxfggg.pjm.domain.agent.host.HostCapabilityBus
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * `pjm.__call(method, argsJson)` 的 Kotlin 侧反射入口（M4 单点转发）。
 *
 * native 只通过 `GetObjectClass + GetMethodID("call", ...)` 调到这一个方法；
 * 路由、权限校验、参数解析、句柄与预算全部在 [HostCapabilityBus] 里。
 * 与 [HostHttpBridge] 一样，墙钟截止时间保存在实例字段里，JNI 签名保持两参不变。
 */
@Keep
internal class HostCapabilityBridge(
    private val bus: HostCapabilityBus?,
) {
    @Volatile
    private var deadlineNanos: Long = 0L

    internal fun beginEvaluation(deadlineNanos: Long) {
        this.deadlineNanos = deadlineNanos
    }

    internal fun endEvaluation() {
        deadlineNanos = 0L
    }

    @Keep
    @Suppress("unused") // 由 native 通过 GetMethodID 反射调用
    fun call(
        method: String,
        argsJson: String,
    ): String {
        val current =
            bus ?: return buildJsonObject {
                put("ok", false)
                put("error", "宿主能力总线不可用")
            }.toString()
        val remainingMs =
            if (deadlineNanos == 0L) {
                Long.MAX_VALUE
            } else {
                ((deadlineNanos - System.nanoTime()) / 1_000_000L).coerceAtLeast(0L)
            }
        return current.dispatch(method, argsJson, remainingMs)
    }
}
