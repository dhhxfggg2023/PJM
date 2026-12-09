package com.dhhxfggg.pjm.domain.ai.gate

import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass
import com.dhhxfggg.pjm.domain.ai.tool.AiTool

/**
 * 能力的裁决闸门。
 *
 * **模型只提议，闸门裁决，领域层执行。** 裁决是**确定性的本地规则**，
 * 不依赖模型判断 —— 让模型自己决定「这个操作要不要问人」等于没设防。
 *
 * ### 两档
 * - [Decision.Allowed]：设置页对应开关已打开，静默执行
 * - [Decision.Rejected]：开关关闭（或恒定拒绝的外发），不执行并把理由回给模型
 *
 * 开关就是授权：用户已经在设置页允许了这类操作，执行时不再弹确认卡。
 * 唯一的授权入口是 [AgentPolicy] 的四个开关。
 */
class PolicyGate(
    private val policy: AgentPolicy,
) {
    /** 裁决结果 */
    sealed class Decision {
        /** 放行，可以执行 */
        data object Allowed : Decision()

        /** 拒绝；[reason] 面向模型与日志，不含用户数据 */
        data class Rejected(
            val reason: String,
        ) : Decision()
    }

    /** 裁决一次工具调用 */
    fun decide(tool: AiTool): Decision =
        when (policy.decisionFor(tool.actionClass)) {
            AgentPolicy.Verdict.Silent -> Decision.Allowed
            AgentPolicy.Verdict.Reject -> Decision.Rejected(reason = reasonFor(tool.actionClass))
        }

    /** 拒绝时给模型看的说明 */
    private fun reasonFor(actionClass: AiActionClass): String =
        when (actionClass) {
            AiActionClass.READ_META -> "当前设置不允许 AI 读取资源柜元数据。可在设置里开启。"
            AiActionClass.READ_CONTENT -> "当前设置不允许 AI 读取内容。可在设置里开启。"
            AiActionClass.SETTINGS -> "当前设置不允许 AI 修改设置。可在设置里开启。"
            AiActionClass.WRITE_CONTENT -> "当前设置不允许 AI 写入数据。可在设置里开启。"
            AiActionClass.DELETE -> "当前设置不允许 AI 删除数据。可在设置里开启。"
            AiActionClass.SYSTEM -> "当前设置不允许 AI 执行系统操作。可在设置里开启。"
            AiActionClass.SEND_OUT -> "该操作会把内容发送到本机之外，不在 AI 的授权范围内。"
            AiActionClass.SEARCH -> "当前设置不允许 AI 联网查询。可在设置里开启。"
        }
}
