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
 * ### 开关就是授权
 * 打开某档开关等于允许 AI 直接做这类操作，静默执行、不再弹确认卡；
 * 关掉才是封死这条路：模型会收到拒绝理由并改用别的方式。
 * 设置页的四个开关是唯一的授权入口，不存在「打开还要再问一次」的二次确认。
 *
 * ### 外发不挂开关
 * [AiActionClass.SEND_OUT] 恒定拒绝：它需要每次明示目标主机，
 * 不是一个可以一直打开的布尔值。
 */
data class AgentPolicy(
    /** 允许 AI 读你的文件（元数据、正文、日志） */
    val allowRead: Boolean = true,
    /** 允许 AI 改动数据（设置、显示名、入库） */
    val allowModify: Boolean = true,
    /** 允许 AI 删除文件或做系统级操作 */
    val allowDelete: Boolean = true,
    /** 允许 AI 联网搜索与读网页 */
    val allowSearch: Boolean = true,
) {
    /**
     * 这个策略对某类动作的裁决档位。
     *
     * 开关打开即静默放行：用户已经在设置页授予了这类权限，
     * 每次操作再弹卡确认等于把一次授权拆成无数次询问。
     */
    fun decisionFor(actionClass: AiActionClass): Verdict =
        when (actionClass) {
            AiActionClass.READ_META, AiActionClass.READ_CONTENT ->
                if (allowRead) Verdict.Silent else Verdict.Reject
            AiActionClass.SETTINGS, AiActionClass.WRITE_CONTENT ->
                if (allowModify) Verdict.Silent else Verdict.Reject
            AiActionClass.DELETE, AiActionClass.SYSTEM ->
                if (allowDelete) Verdict.Silent else Verdict.Reject
            AiActionClass.SEARCH ->
                if (allowSearch) Verdict.Silent else Verdict.Reject
            AiActionClass.SEND_OUT -> Verdict.Reject
        }

    /** 策略档位的裁决结果（与 PolicyGate.Decision 区分：这层只说「该走哪条路」） */
    enum class Verdict {
        /** 静默执行 */
        Silent,

        /** 拒绝 */
        Reject,
    }

    /** 这个策略下允许的动作类别（供界面展示「当前授权范围」用） */
    fun allows(actionClass: AiActionClass): Boolean = decisionFor(actionClass) != Verdict.Reject
}
