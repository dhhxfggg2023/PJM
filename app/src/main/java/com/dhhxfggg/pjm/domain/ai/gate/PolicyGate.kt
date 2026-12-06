package com.dhhxfggg.pjm.domain.ai.gate

import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass
import com.dhhxfggg.pjm.domain.ai.tool.AiTool

/**
 * 能力的裁决闸门。
 *
 * **模型只提议，闸门裁决，领域层执行。** 裁决是**确定性的本地规则**，
 * 不依赖模型判断 —— 让模型自己决定「这个操作要不要问人」等于没设防。
 *
 * ### 三档
 * - [Decision.Allowed]：静默执行
 * - [Decision.NeedsApproval]：先把提议交给用户，用户点确认后才执行
 * - [Decision.Rejected]：不执行，把理由回给模型（让它改用别的方式）
 *
 * ### 批准是**一次性**的
 * 用户点一次「允许」只放行这一次调用，不是给该类别开一个长期开关。
 * 长期开关在设置页（[AgentPolicy]）里，两者的语义不同：
 * 一个是「这次可以」，一个是「以后都不用问」。
 */
class PolicyGate(
    private val policy: AgentPolicy,
) {
    /** 裁决结果 */
    sealed class Decision {
        /** 放行，可以执行 */
        data object Allowed : Decision()

        /**
         * 需要用户批准。
         *
         * [toolName] 与 [summary] 用于提议卡：用户必须看清「要做什么」才可能做对决定，
         * 所以 summary 由**代码**生成（不是模型自由发挥）——
         * 模型负责说想做什么，代码负责用可核对的措辞描述它。
         */
        data class NeedsApproval(
            val toolName: String,
            val summary: String,
        ) : Decision()

        /** 拒绝；[reason] 面向模型与日志，不含用户数据 */
        data class Rejected(
            val reason: String,
        ) : Decision()
    }

    /** 裁决一次工具调用 */
    fun decide(tool: AiTool): Decision =
        when (policy.decisionFor(tool.actionClass)) {
            AgentPolicy.Verdict.Silent -> Decision.Allowed
            AgentPolicy.Verdict.Approval -> Decision.NeedsApproval(toolName = tool.name, summary = summaryFor(tool))
            AgentPolicy.Verdict.Reject -> Decision.Rejected(reason = reasonFor(tool.actionClass))
        }

    /**
     * 给用户看的操作摘要。
     *
     * 用**动作类别的固定措辞**而不是模型的描述：
     * 模型的 description 是给模型自己看的（可能被注入影响），
     * 而批准界面上的话必须是可信的、可核对的。
     */
    private fun summaryFor(tool: AiTool): String =
        when (tool.actionClass) {
            AiActionClass.READ_CONTENT -> "读取内容：${tool.name}"
            AiActionClass.SETTINGS -> "修改设置：${tool.name}"
            AiActionClass.WRITE_CONTENT -> "写入数据：${tool.name}"
            AiActionClass.DELETE -> "删除数据：${tool.name}"
            AiActionClass.SYSTEM -> "系统操作：${tool.name}"
            AiActionClass.SEND_OUT -> "外发内容：${tool.name}"
            AiActionClass.READ_META -> "读取信息：${tool.name}"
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
        }
}
