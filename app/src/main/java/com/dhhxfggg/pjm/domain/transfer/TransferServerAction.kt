package com.dhhxfggg.pjm.domain.transfer

import android.os.Build
import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass
import com.dhhxfggg.pjm.domain.capability.AppAction
import com.dhhxfggg.pjm.domain.capability.AppActionDescriptor
import com.dhhxfggg.pjm.domain.capability.AppActionResult
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 「传到电脑」服务开关，走 [TransferServerRuntime] 这个唯一所有者。
 *
 * AI 和设置页都执行同一段代码；不存在「UI 能开、AI 只能看」的第二条路径。
 */
@Singleton
class TransferServerAction
    @Inject
    constructor(
        private val runtime: TransferServerControl,
    ) : AppAction {
        override val descriptor: AppActionDescriptor =
            AppActionDescriptor(
                id = ID,
                title = "传输服务",
                description = "开启或关闭手机端的文件传输服务（只监听 127.0.0.1:8787，供电脑端经 adb 隧道连接）。开启前请确认电脑端 PJM-Link 已启动。",
                parameters = """{"type":"object","properties":{"enabled":{"type":"boolean","description":"true 开启，false 关闭"}},"required":["enabled"]}""",
                readOnly = false,
                actionClass = AiActionClass.SETTINGS,
            )

        override suspend fun read(): JsonElement {
            val state = runtime.state.value
            return buildJsonObject {
                put("running", JsonPrimitive(state.running))
                put("starting", JsonPrimitive(state.starting))
                put("port", JsonPrimitive(state.port))
                put("pcOnline", JsonPrimitive(state.pcOnline))
                put("pcRoot", JsonPrimitive(state.pcRoot))
                put("pcFree", JsonPrimitive(state.pcFree))
                put("pcTotal", JsonPrimitive(state.pcTotal))
            }
        }

        override suspend fun execute(args: Map<String, JsonElement>): AppActionResult {
            val enabled =
                (args["enabled"] as? JsonPrimitive)
                    ?.content
                    ?.trim()
                    ?.toBooleanStrictOrNull()
                    ?: return AppActionResult.Failed("enabled 必须是 true 或 false")
            // Android 10 及以下的令牌文件在共享存储里，UI 有一张显式风险确认。
            // AI 不能绕过它静默开启；这类设备请用户走设置页确认。
            if (enabled && Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                return AppActionResult.Failed(
                    "Android 10 及以下开启传输服务需要先在设置页确认「令牌可被同机应用读取」的风险。",
                )
            }
            val error = runtime.setEnabled(enabled)
            if (error != null) return AppActionResult.Failed(error)
            return AppActionResult.Ok(
                message = if (enabled) "传输服务已开启" else "传输服务已关闭",
                state = read(),
            )
        }

        companion object {
            const val ID = "transfer.server"
        }
    }
