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
 * - [Decision.NeedsApproval]：执行前问一次，由用户当场决定
 * - [Decision.Rejected]：拒绝，不执行并把理由回给模型
 *
 * ### 为什么要有中间那档
 *
 * 两档模型里「允许」= 静默执行。于是「允许 AI 改设置」意味着
 * 「AI 随时能改设置，不问」，「允许 AI 删文件」意味着「AI 说删就删」——
 * 一个能删你文件的 AI，不该由一个布尔开关就交出全部权限。
 *
 * 业界也是三档：Claude Code 的 deny/ask/allow、Codex 的 sandbox×approval、
 * MCP 的 tool annotations。
 *
 * ### 授权是**请求开始时的快照**
 *
 * [ChatService] 在一轮开始时读一次策略，整轮都用这一份。
 * 所以用户在请求进行中关掉「允许删除」，**本轮仍然会删**。
 *
 * 这是有意的：闸门要在执行前**确定性地**裁决同一个动作，
 * 不能因为用户中途改了设置而出现「同一轮里前后不一致」的结果。
 * 下一轮开始时新设置自然生效。
 */
class PolicyGate(
    private val policy: AgentPolicy,
    /**
     * 用户在工具清单里逐个停用的能力名。
     *
     * 它**优先于**类别裁决：一个被单独停用的能力，无论所在类别是「允许」还是
     * 「每次询问」，都直接拒绝。理由见 [com.dhhxfggg.pjm.domain.ai.tool.ToolPreferencesStore]：
     * 类别粒度回答不了「这一类里某一件我不想让它做」，而如果这里只是不执行
     * 而返回「询问」，用户点的每一次确认都只是在重复他已经表达过的意思。
     */
    private val disabled: Set<String> = emptySet(),
) {
    /** 裁决结果 */
    sealed class Decision {
        /** 放行，可以执行 */
        data object Allowed : Decision()

        /**
         * 需要用户批准后才能执行。
         *
         * @param tool 要执行的工具（界面要显示它要做什么）
         * @param reason 给模型看的说明：为什么需要批准
         */
        data class NeedsApproval(
            val tool: AiTool,
            val reason: String,
        ) : Decision()

        /** 拒绝；[reason] 面向模型与日志，不含用户数据 */
        data class Rejected(
            val reason: String,
        ) : Decision()
    }

    /** 裁决一次工具调用 */
    fun decide(tool: AiTool): Decision {
        // 单独停用优先：它比类别更窄，也更晚被用户表达
        if (tool.name in disabled) return Decision.Rejected(reason = DISABLED_REASON)
        return when (policy.decisionFor(tool.actionClass)) {
            AgentPolicy.Access.Allow -> Decision.Allowed
            AgentPolicy.Access.Ask ->
                Decision.NeedsApproval(
                    tool = tool,
                    reason = approvalReason(tool.actionClass),
                )
            AgentPolicy.Access.Deny -> Decision.Rejected(reason = reasonFor(tool.actionClass))
        }
    }

    /** 拒绝时给模型看的说明 */
    private fun reasonFor(actionClass: AiActionClass): String =
        when (actionClass) {
            AiActionClass.READ_META -> "当前设置不允许 AI 读取资源柜元数据。可在设置里开启。"
            AiActionClass.READ_CONTENT -> "当前设置不允许 AI 读取内容。可在设置里开启。"
            AiActionClass.SETTINGS -> "当前设置不允许 AI 修改设置。可在设置里开启。"
            AiActionClass.WRITE_CONTENT -> "当前设置不允许 AI 写入数据。可在设置里开启。"
            AiActionClass.DELETE -> "当前设置不允许 AI 删除数据。可在设置里开启。"
            AiActionClass.SYSTEM -> "当前设置不允许 AI 执行系统级操作（含安装插件）。可在设置里开启。"
            AiActionClass.SEND_OUT -> "该操作会把内容发送到本机之外，不在 AI 的授权范围内。"
            AiActionClass.SEARCH -> "当前设置不允许 AI 联网查询。可在设置里开启。"
            AiActionClass.DOWNLOAD -> "当前设置不允许 AI 联网下载文件（需要「联网」与「修改」都允许）。"
        }

    /** 需要批准时给模型看的说明 */
    private fun approvalReason(actionClass: AiActionClass): String =
        when (actionClass) {
            AiActionClass.READ_META, AiActionClass.READ_CONTENT ->
                "这个操作要读取你的文件内容，需要你确认。"
            AiActionClass.SETTINGS -> "这个操作要修改设置，需要你确认。"
            AiActionClass.WRITE_CONTENT -> "这个操作要改动你的数据，需要你确认。"
            AiActionClass.DELETE -> "这个操作要删除数据，需要你确认。"
            AiActionClass.SYSTEM -> "这个操作要动系统级的东西（例如装一个新能力进来），需要你确认。"
            AiActionClass.SEARCH -> "这个操作要联网查询，需要你确认。"
            AiActionClass.DOWNLOAD -> "这个操作要从网上下载文件并写进资源柜，需要你确认。"
            AiActionClass.SEND_OUT -> "该操作会把内容发送到本机之外，不在 AI 的授权范围内。"
        }

    companion object {
        /** 被单独停用时回给模型的话。要给出恢复路径，否则它只会重复尝试 */
        const val DISABLED_REASON = "这个能力已被用户在设置里单独停用，不要再用它。可以在设置 → AI 助手 → 工具清单里重新启用。"
    }
}
