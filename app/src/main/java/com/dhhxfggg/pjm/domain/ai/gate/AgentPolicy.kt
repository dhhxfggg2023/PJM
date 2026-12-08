package com.dhhxfggg.pjm.domain.ai.gate

import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass

/**
 * AI 的授权范围：**三个开关，按「这件事最坏能造成什么」分组**。
 *
 * ### 为什么按「后果」分三档，而不是一类动作一个开关
 * 一类动作一个开关（读元数据 / 读内容 / 改设置 / 写数据 / 删数据 / 系统操作）时，
 * 开关排在一起，普通用户根本判断不出「改设置」和「写数据」对他的实际差别 ——
 * 它们都是「AI 动我的东西」，也都要先问人。开关越多，用户越倾向于
 * 全部打开（图省事）或全部关掉（怕出事），两种结果都让这套设置失去意义。
 *
 * 按**后果**分三档，每一档回答一个用户真会问自己的问题：
 *
 * | 开关 | 覆盖 | 最坏后果 |
 * |---|---|---|
 * | [allowRead] | 读元数据、读文件内容与日志 | 隐私：AI 看到你的文件内容 |
 * | [allowModify] | 改设置、改名与入库 | 可逆：改了能改回来 |
 * | [allowDelete] | 删除文件、系统级操作 | 不可逆：文件没了 |
 * | [allowSearch] | 联网搜索、按 URL 读网页 | 外泄：检索词可能带上下文 |
 *
 * ### 为什么联网单独一个开关
 * 前三个开关回答的是「AI 能不能动**我手机里的东西**」，联网回答的是
 * 「AI 能不能**出门查东西**」—— 这是另一个方向，混进任何一档都会出错：
 * 并进「读」会让搜索跟着读文件的开关一起被关掉；
 * 并进「外发」（恒定拒绝）则搜索永远不可用。
 *
 * ### 「开」不等于免检
 * 除读元数据外，开着的类别默认弹卡问人。开关管的是「这条路存不存在」，
 * 不是「以后都不用问了」—— 后者是用户在弹卡上点「始终允许这个操作」的授权。
 * 关掉才是真的把路封死：模型会收到拒绝理由并改用别的方式。
 *
 * ### 外发不挂开关
 * [AiActionClass.SEND_OUT] 恒定拒绝：它需要每次明示目标主机，
 * 不是一个可以一直打开的布尔值。
 */
data class AgentPolicy(
    /** 允许 AI 读你的文件（元数据、正文、日志）—— 默认开，读正文仍需批准 */
    val allowRead: Boolean = true,
    /** 允许 AI 改动数据（设置、显示名、入库）—— 默认开，执行前批准 */
    val allowModify: Boolean = true,
    /** 允许 AI 删除文件或做系统级操作 —— 默认开，但这是**不可逆**的一档，执行前批准 */
    val allowDelete: Boolean = true,
    /** 允许 AI 联网搜索与读网页 —— 默认开，执行前批准 */
    val allowSearch: Boolean = true,
) {
    /**
     * 这个策略对某类动作的裁决档位。
     *
     * 读元数据（列资源柜的名字、大小、时间）无副作用，开了就静默放行 ——
     * 否则每次问「能不能看一眼文件列表」会把交互拖垮。
     * 其余默认批准后才放行：它们的共同点是「改动了用户的东西」，哪怕可逆也该让人看见。
     * 用户可以在弹卡上点「始终允许这个操作」，让常用工具以后不再询问。
     */
    fun decisionFor(actionClass: AiActionClass): Verdict =
        when (actionClass) {
            AiActionClass.READ_META ->
                if (allowRead) Verdict.Silent else Verdict.Reject
            AiActionClass.READ_CONTENT ->
                if (allowRead) Verdict.Approval else Verdict.Reject
            AiActionClass.SETTINGS, AiActionClass.WRITE_CONTENT ->
                if (allowModify) Verdict.Approval else Verdict.Reject
            AiActionClass.DELETE, AiActionClass.SYSTEM ->
                if (allowDelete) Verdict.Approval else Verdict.Reject
            AiActionClass.SEARCH ->
                if (allowSearch) Verdict.Approval else Verdict.Reject
            AiActionClass.SEND_OUT -> Verdict.Reject
        }

    /** 策略档位的裁决结果（与 PolicyGate.Decision 区分：这层只说「该走哪条路」） */
    enum class Verdict {
        /** 静默执行 */
        Silent,

        /** 执行前必须用户确认 */
        Approval,

        /** 拒绝 */
        Reject,
    }

    /** 这个策略下允许的动作类别（供界面展示「当前授权范围」用） */
    fun allows(actionClass: AiActionClass): Boolean = decisionFor(actionClass) != Verdict.Reject
}
