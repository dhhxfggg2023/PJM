package com.dhhxfggg.pjm.domain.ai.gate

import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass

/**
 * AI 的约束范围：**每一类动作的审批档位**。
 *
 * ### 核心模型
 * 动作类别不是「能不能做」的开关，而是「要不要问人」的档位。
 * 同一份工具目录挂不同的策略，就得到不同的可用范围 ——
 * 这才是「人能设置约束范围」的实现方式。
 *
 * ### 三档而不是两档
 * - [Verdict.Silent]：静默执行（只读元数据这类无副作用的）
 * - [Verdict.Approval]：执行前必须由用户点一次确认（写入、删除、改设置）
 * - [Verdict.Reject]：拒绝，理由回给模型
 *
 * ### 开关的语义
 * 每个开关的「开」不代表免检，只代表**这条路存在**：
 * 除 [AiActionClass.READ_META] 外，开着的类别仍然逐次批准。
 * 关掉才是「这条路不存在」—— 模型会收到拒绝理由并改用别的方式。
 *
 * ### 外发不挂开关
 * [AiActionClass.SEND_OUT] 恒定拒绝：它需要的是每次明示目标主机，
 * 不是一个可以一直打开的布尔值。
 */
data class AgentPolicy(
    /** 允许静默读取元数据（列资源柜：名字、分类、大小、时间） */
    val allowReadMeta: Boolean = true,
    /** 是否允许读取内容（文件正文、诊断日志）—— 默认关；开着也要逐次批准 */
    val allowReadContent: Boolean = false,
    /** 是否允许设置类动作（换壁纸、主题、缩放）—— 需批准 */
    val allowSettings: Boolean = true,
    /** 是否允许写入类动作（改显示名、入库）—— 需批准 */
    val allowWriteContent: Boolean = true,
    /** 是否允许删除类动作 —— 需批准，且默认**开启**（因为批准是交互式的） */
    val allowDelete: Boolean = true,
    /** 是否允许系统类动作（备份、导出、权限）—— 需批准 */
    val allowSystem: Boolean = true,
) {
    /**
     * 这个策略对某类动作的裁决档位。
     *
     * 注意语义：[AiActionClass.SEND_OUT] 恒定为拒绝，
     * 因为它涉及把用户数据发给第三方，不该被一个布尔开关放行 ——
     * 它需要的是每次明示目标主机。
     */
    fun decisionFor(actionClass: AiActionClass): Verdict =
        when (actionClass) {
            AiActionClass.READ_META ->
                if (allowReadMeta) Verdict.Silent else Verdict.Reject
            // 内容读取是唯一「开关直接决定要不要问」的类别：
            // 关着 = 每次都要问（并非禁止），开着 = 静默读。
            // 这样默认状态下助手仍然能读日志排查问题，只是每次需要人点一下。
            AiActionClass.READ_CONTENT ->
                if (allowReadContent) Verdict.Silent else Verdict.Approval
            AiActionClass.SETTINGS ->
                if (allowSettings) Verdict.Approval else Verdict.Reject
            AiActionClass.WRITE_CONTENT ->
                if (allowWriteContent) Verdict.Approval else Verdict.Reject
            AiActionClass.DELETE ->
                if (allowDelete) Verdict.Approval else Verdict.Reject
            AiActionClass.SYSTEM ->
                if (allowSystem) Verdict.Approval else Verdict.Reject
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
