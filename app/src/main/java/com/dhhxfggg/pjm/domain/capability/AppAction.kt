package com.dhhxfggg.pjm.domain.capability

import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass
import kotlinx.serialization.json.JsonElement

/**
 * 一个「用户能在界面上做、AI 也应该能做」的动作。
 *
 * ### 为什么不是另一套设置白名单
 * 以前的 `update_setting` 只认识手写的 11 个 key；UI 上新增一个开关，
 * AI 就多一个做不到的洞。能力描述把「是什么、参数、当前值、怎么执行」
 * 放在同一个所有者里，UI 和 AI 都从这里取事实。
 *
 * 第一版先把运行时动作（传输服务）接进来；纯偏好项仍走 SettingsManager，
 * 后续逐项迁移，而不是一次重写所有设置页。
 */
data class AppActionDescriptor(
    val id: String,
    val title: String,
    val description: String,
    /** 给模型看的 JSON Schema；空对象表示无参数 */
    val parameters: String,
    /** 只读能力只需要 [AppAction.read]；执行入口会拒绝 */
    val readOnly: Boolean,
    val actionClass: AiActionClass,
)

/** 一次能力执行的结果；message 是给用户/模型看的下一步说明 */
sealed interface AppActionResult {
    data class Ok(
        val message: String,
        val state: JsonElement? = null,
    ) : AppActionResult

    data class Failed(
        val message: String,
    ) : AppActionResult
}

interface AppAction {
    val descriptor: AppActionDescriptor

    /** 当前状态；只读和可写动作都必须可读 */
    suspend fun read(): JsonElement

    /** 执行动作；只读动作返回 Failed */
    suspend fun execute(args: Map<String, JsonElement>): AppActionResult
}
