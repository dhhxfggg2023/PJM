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
 * ### 批准可以是「一次」也可以是「以后都不问」
 * 用户点「允许」只放行这一次；点「始终允许此操作」会把工具名记进
 * [AgentPolicyStore]，以后同名工具直接放行。两种选择都保留：
 * 谨慎的操作仍可逐次确认，常用的操作免打扰。
 *
 * [alwaysAllowed] 由调用方从持久化存储读出后传入 —— 闸门本身不读存储，
 * 保持「确定性本地规则」的身份，方便单测。
 */
class PolicyGate(
    private val policy: AgentPolicy,
    private val alwaysAllowed: Set<String> = emptySet(),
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
            // 用户点过「始终允许」的工具直接放行，不再弹卡。
            // 拒绝档优先级最高：把开关关掉后立即生效，覆盖此前的「始终允许」。
            AgentPolicy.Verdict.Approval ->
                if (tool.name in alwaysAllowed) {
                    Decision.Allowed
                } else {
                    Decision.NeedsApproval(toolName = tool.name, summary = summaryFor(tool))
                }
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
            AiActionClass.SEARCH -> "联网查询：${tool.name}"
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
            AiActionClass.SEARCH -> "当前设置不允许 AI 联网查询。可在设置里开启。"
        }
}
