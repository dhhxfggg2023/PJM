package com.dhhxfggg.pjm.domain.ai.tool

import com.dhhxfggg.pjm.domain.ai.ToolEnvelope
import com.dhhxfggg.pjm.domain.util.UiText
import kotlinx.serialization.json.JsonElement

/**
 * 动作类别：能力的审批档位。
 *
 * 类别不是「能不能做」的开关，而是「要不要问人」的档位 ——
 * 同一份能力清单挂不同的默认审批策略，就得到不同的可用范围。
 */
enum class AiActionClass {
    /** 列文件、分类统计、最近导入等元信息 —— 默认放行 */
    READ_META,

    /** 打开文件、读文本内容 —— 需批准 */
    READ_CONTENT,

    /** 把内容发给远端模型 —— 需批准，且必须明示目标主机名 */
    SEND_OUT,

    /**
     * 主动访问外部网络（联网搜索、按 URL 读网页）。
     *
     * ### 为什么它单独成一类，不并进 [SEND_OUT]
     * [SEND_OUT] 说的是「把你手机里的内容发出去」，那一类**恒定拒绝** ——
     * 因为它必须每次明示目标主机，不是一个能一直打开的开关。
     *
     * 而这里说的是「让 AI 去外面查点东西」：发出去的是它自己拟的检索词，
     * 不是用户的文件。两者对隐私的含义完全不同，混成一类要么让搜索永远不可用，
     * 要么把「把文件发出去」也一起放行了。
     *
     * ### 为什么要用户批准
     * 检索词是模型根据上下文拟的，理论上可能带上用户刚才聊的内容。
     * 所以默认走批准，用户点过「始终允许」之后才免打扰。
     */
    SEARCH,

    /** 改显示名、入库、打包混淆 —— 需批准 */
    WRITE_CONTENT,

    /**
     * 从外部地址把文件下载进本机。
     *
     * ### 为什么它不能并进 [WRITE_CONTENT] 或 [SEARCH]
     * 这两个类别各自只描述了一半：**下载同时是联网与写库**。
     * 并进 [SEARCH] 会让「允许联网搜索」顺带允许模型往库里塞任意文件；
     * 并进 [WRITE_CONTENT] 又会让关掉联网的人照样被模型驱动去抓任意地址。
     *
     * 所以它单独成一类，由 [com.dhhxfggg.pjm.domain.ai.gate.AgentPolicy.decisionFor]
     * 取「联网」与「修改」两项里**更严**的那个 —— 任一项是「每次询问」就问，
     * 任一项是「拒绝」就拒绝。规则是确定性的，不依赖模型自我约束。
     */
    DOWNLOAD,

    /** 删文件、清缓存 —— 永远需批准 */
    DELETE,

    /** 换背景、主题、缩放 —— 需批准 */
    SETTINGS,

    /** 备份、导出、快捷方式、系统权限 —— 需批准 */
    SYSTEM,
}

/**
 * 这个类别能不能被「本会话内不再询问」记住。
 *
 * 只读与联网检索可以：它们不改数据，而且联网外发还要再过一道
 * 出站内容审查（见 ChatService.outboundLeakReason）。
 *
 * 写入、设置、下载、删除、系统操作**永远逐次确认**：
 * 用户在一次改名之后勾了「本会话不再询问」，不该等于把同会话里
 * 任意改名的权力都交出去（见 SessionGrants 的边界说明）。
 */
val AiActionClass.isSessionGrantable: Boolean
    get() =
        when (this) {
            AiActionClass.READ_META,
            AiActionClass.READ_CONTENT,
            AiActionClass.SEARCH,
            -> true

            AiActionClass.SEND_OUT,
            AiActionClass.WRITE_CONTENT,
            AiActionClass.DOWNLOAD,
            AiActionClass.DELETE,
            AiActionClass.SETTINGS,
            AiActionClass.SYSTEM,
            -> false
        }

/**
 * 一个 AI 可调用的工具。
 *
 * 工具目录是**能力清单**，不是安全边界。安全边界在闸门
 * （[com.dhhxfggg.pjm.domain.ai.gate.PolicyGate]）：同一个目录挂不同策略，
 * 就得到不同的可用范围。
 *
 * ### 为什么边界不放在「有没有注册写工具」上
 * 那样一来策略只能整体放行或整体禁止，没法做到「允许改设置、但不许删文件」。
 * 现在每个工具声明自己的 [actionClass]，策略按类别逐项裁决 ——
 * 这才是「人能设置约束范围」的实现方式。
 *
 * ### 工具自己仍然不做确认
 * 工具只管执行，**不弹任何确认**。要不要问人由闸门决定，
 * 这样同一个工具在不同策略下的行为才一致，也不会出现「工具自己忘了问」的漏洞。
 */
interface AiTool {
    /** 工具名，模型用它来调用 */
    val name: String

    /** 给模型看的一句话说明 */
    val description: String

    /** 动作类别，决定审批策略 */
    val actionClass: AiActionClass

    /** 参数说明（JSON Schema 精简版），告诉模型这个工具要什么 */
    val parameters: String

    /**
     * 「本会话内不再询问」的绑定范围；默认 [SessionGrantScope.PER_TOOL] 按工具名记账。
     * 按单一文件读取的工具应声明 [SessionGrantScope.PER_CABINET_FILE] 并覆写 [sessionGrantFileKey]。
     */
    val sessionGrantScope: SessionGrantScope get() = SessionGrantScope.PER_TOOL

    /**
     * 把本次调用参数解析成库内实体的权威 `relativePath`，供会话免审键使用。
     *
     * 必须与 [execute] 解析目标文件的路径规则一致（共用同一提取函数）；
     * 参数缺失、冲突或查不到库内实体时返回 null，表示本次调用不可被会话免审记住。
     */
    suspend fun sessionGrantFileKey(args: Map<String, JsonElement>): String? = null

    /**
     * 执行。
     *
     * 返回**类型化信封**（[ToolEnvelope]）而不是裸字符串 ——
     * 理由见 [ToolEnvelope] 的注释：工具输出会整段进模型上下文，
     * 裸字符串让「工具输出」和「用户的话」在模型眼里无法区分，
     * 用户文件里的恶意内容就能借这个口子注入指令。
     *
     * @param args 参数，由模型给的 JSON
     */
    suspend fun execute(args: Map<String, JsonElement>): ToolEnvelope

    /**
     * 单次执行的时间上限（毫秒）。
     *
     * ### 为什么每个工具自己声明，而不是全局一个数
     * 「读一个文本文件」和「解几百 MB 的压缩包」不是一个量级。统一写死只能取
     * 最大公约数：要么把合法的慢工具判成超时，要么让卡死的快工具挂上几分钟。
     *
     * ### 为什么必须有上限
     * 工具里跑的是 IO 与解析。没有上限，一个卡住的工具就让整轮对话**再也回不来** ——
     * 而界面上的停止键要等这一轮结束才生效。
     *
     * 默认 120 秒，与 AstrBot 的 `ContextWrapper.tool_call_timeout`（其 agent run
     * 上下文的默认值）一致；超时由 ChatService 统一执行与上报，工具自己不用管。
     */
    val timeoutMs: Long get() = DEFAULT_TOOL_TIMEOUT_MS

    /**
     * 这个工具的哪些参数会**离开本机**；null = 没有参数外发。
     *
     * ### 为什么需要它
     *
     * 动作类别 [AiActionClass.SEARCH] 说的是「让 AI 去外面查东西」，
     * 发出去的是模型自己拟的**检索词**。但模型可以把用户文件里的内容
     * 拼进检索词 —— 于是文件内容照样出了本机，而闸门只看得到「这是个搜索」。
     *
     * 声明了外发载荷之后，闸门可以在执行前检查：这份载荷里是不是
     * 含有本轮已经从用户文件里读到的内容。含有就拒绝。
     *
     * 默认 null（不外发任何参数），所以绝大多数工具不用改。
     */
    fun outboundPayload(args: Map<String, JsonElement>): String? = null

    /**
     * 审批卡上必须让用户亲眼看到、但塞不进参数摘要的要点。
     *
     * ### 为什么需要它
     * 参数摘要（见 ChatApprovalCoordinator.target）只摊开「键=值」，且长值一律不上卡。
     * 这对改名、改设置这类工具刚好够用 —— 看到 `path=x` 就知道要改什么。
     *
     * 但有一类工具，用户要批准的**不是参数，而是参数所声明的权力**：
     * 安装一个插件时，真正决定要不要装的是「它能访问哪些主机、能不能用凭据」，
     * 而那是 manifest 里的一个子结构，摘要里只会显示成 `manifest={...` 被截断的一行。
     * 用户看不见权限清单就点「允许」，等于把「安装时是唯一一次审视机会」
     * 这条设计前提直接作废。
     *
     * ### 约束
     * 返回的是**给人看的短句**，每行一条。实现方必须自己把它压到一屏能读完的长度：
     * 这里没有截断保护，因为截断一条权限说明正好会把「还包括」那部分掐掉。
     * 默认空 —— 绝大多数工具不需要它。
     */
    fun approvalHighlights(args: Map<String, JsonElement>): List<String> = emptyList()

    /**
     * 与 [approvalHighlights] 同义、但返回可延迟本地化的文本。
     *
     * 默认把 [approvalHighlights] 的短句原样透传（绝大多数工具返回的是参数值/外部数据）；
     * 含宿主固定措辞的工具（例如插件安装的权限清单）覆写本方法，让标签走字符串资源、
     * 插件名/主机名等外部数据作为模板参数保留。
     */
    fun approvalHighlightTexts(args: Map<String, JsonElement>): List<UiText> = approvalHighlights(args).map { UiText.DynamicString(it) }

    companion object {
        /** 默认执行上限：够慢工具跑完，又不至于让一次卡死变成永久挂起 */
        const val DEFAULT_TOOL_TIMEOUT_MS = 120_000L
    }
}
