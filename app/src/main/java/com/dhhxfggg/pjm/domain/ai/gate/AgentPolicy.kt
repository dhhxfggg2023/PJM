package com.dhhxfggg.pjm.domain.ai.gate

import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass

/**
 * 授权范围：每个动作类别一个档位。
 *
 * ### 三个档位
 * - [Verdict.Silent]：静默执行（用户已经授权这类操作）
 * - [Verdict.Ask]：执行前问一次（用户当场决定）
 * - [Verdict.Reject]：拒绝（这条路彻底封死）
 *
 * ### 为什么要三档而不是「允许 / 拒绝」两档
 *
 * 两档模型里，「允许」= 静默执行、「拒绝」= 不做。
 * 于是「允许 AI 改设置」就意味着「AI 随时能改设置，不问」。
 * 而「允许 AI 删文件」意味着「AI 说删就删」——
 * 一个能删你文件的 AI，不该由一个布尔开关就交出全部权限。
 *
 * 业界共识也是三档：Claude Code 的 deny/ask/allow、
 * Codex 的 sandbox×approval 两个正交轴、MCP 的四个 tool annotation。
 * 它们都承认「要问 / 不问 / 不能做」是**三个不同状态**。
 *
 * ### 默认档位按「最坏后果」定
 *
 * | 档位 | 覆盖 | 为什么这样定 |
 * |---|---|---|
 * | Silent | 读元数据、读内容 | 读了不改，最坏是隐私；用户开了「允许读」就是想让它能查 |
 * | Ask | 改设置、写数据、联网 | 可逆或有明确外部动作，值得问一句 |
 * | Ask（永远） | 删文件、系统操作 | 不可逆；这一档**不参与**「本会话内允许」 |
 * | Reject | 外发内容 | 必须每次明示目标主机，不是能一直打开的开关 |
 *
 * ### 「开关」与「档位」的关系
 *
 * 设置页的四个开关现在管的是**上限**：开关关掉 = 该类别一律拒绝；
 * 开关打开 = 该类别至少可以是 Ask（默认档位）。
 * 用户可以在设置里把某类从 Ask 改成 Silent（「以后别问了」），
 * 也可以在提议卡上临时选「本会话内允许」。
 */
data class AgentPolicy(
    /** 允许 AI 读你的文件（元数据、正文、日志）；false = 一律拒绝 */
    val allowRead: Boolean = true,
    /** 允许 AI 改动数据（设置、显示名、入库）；false = 一律拒绝 */
    val allowModify: Boolean = true,
    /** 允许 AI 删除文件或做系统级操作；false = 一律拒绝 */
    val allowDelete: Boolean = true,
    /** 允许 AI 联网搜索与读网页；false = 一律拒绝 */
    val allowSearch: Boolean = true,
    /**
     * 读类操作要不要问一次。
     *
     * 默认 false（静默）：用户开了「允许读」就是想让它能查东西，
     * 每读一个文件弹一次卡会把这项能力变得没法用。
     */
    val askBeforeRead: Boolean = false,
    /**
     * 改动类操作要不要问一次。
     *
     * 默认 true：改名、换设置这类动作可逆，但用户不一定想被 AI 随手改。
     */
    val askBeforeModify: Boolean = true,
    /**
     * 联网类操作要不要问一次。
     *
     * 默认 true：联网会把内容发出去，用户有权知道。
     */
    val askBeforeSearch: Boolean = true,
    /**
     * 删除类操作要不要问一次。
     *
     * 默认 true，而且**永远**为 true —— 删除不可逆，这一档不参与
     * 「本会话内允许」这类批量授权。
     */
    val askBeforeDelete: Boolean = true,
) {
    /**
     * 这个策略对某类动作的裁决档位。
     *
     * 顺序：**拒绝优先**。开关关掉时不管 Ask 标志如何，一律拒绝 ——
     * 「允许」是上限，不是「必须允许」。
     */
    fun decisionFor(actionClass: AiActionClass): Verdict =
        when (actionClass) {
            AiActionClass.READ_META, AiActionClass.READ_CONTENT ->
                if (!allowRead) {
                    Verdict.Reject
                } else if (askBeforeRead) {
                    Verdict.Ask
                } else {
                    Verdict.Silent
                }

            AiActionClass.SETTINGS, AiActionClass.WRITE_CONTENT ->
                if (!allowModify) {
                    Verdict.Reject
                } else if (askBeforeModify) {
                    Verdict.Ask
                } else {
                    Verdict.Silent
                }

            // 删除与系统操作：这一档永远逐次确认，不参与批量授权。
            AiActionClass.DELETE, AiActionClass.SYSTEM ->
                if (!allowDelete) {
                    Verdict.Reject
                } else {
                    Verdict.Ask
                }

            AiActionClass.SEARCH ->
                if (!allowSearch) {
                    Verdict.Reject
                } else if (askBeforeSearch) {
                    Verdict.Ask
                } else {
                    Verdict.Silent
                }

            // 外发恒定拒绝：它必须每次明示目标主机，不是一个能一直打开的开关。
            AiActionClass.SEND_OUT -> Verdict.Reject
        }

    /** 策略档位的裁决结果（与 PolicyGate.Decision 区分：这层只说「该走哪条路」） */
    enum class Verdict {
        /** 静默执行 */
        Silent,

        /** 执行前问一次 */
        Ask,

        /** 拒绝 */
        Reject,
    }

    /** 这个策略下允许的动作类别（供界面展示「当前授权范围」用） */
    fun allows(actionClass: AiActionClass): Boolean = decisionFor(actionClass) != Verdict.Reject
}
