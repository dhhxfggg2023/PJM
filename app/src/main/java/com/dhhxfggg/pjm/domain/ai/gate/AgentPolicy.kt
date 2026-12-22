package com.dhhxfggg.pjm.domain.ai.gate

import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass

/**
 * 授权范围：每个能力域一个档位。
 *
 * ### 三档，而不是「开 / 关」两个开关
 *
 * 两档模型里「允许」= 静默执行，「拒绝」= 不做。于是「允许 AI 改设置」就意味着
 * 「AI 随时能改设置，不问」，「允许 AI 删文件」意味着「AI 说删就删」——
 * 一个能删你文件的 AI，不该由一个布尔开关就交出全部权限。
 *
 * 业界共识也是三档：Claude Code 的 deny/ask/allow、
 * Codex 的 sandbox × approval、MCP 的 tool annotations。
 * 「允许 / 每次询问 / 拒绝」确实是三个不同的状态，而不是某个开关的两种表现。
 *
 * ### 默认每次询问（产品规则）
 * 新装应用时四档默认都是 [Access.Ask]：
 *  - 任何工具执行前都会弹提议卡（审批卡）等用户当场决定，**没有允许就绝不静默执行**；
 *  - 拒绝 = 这条路不存在；允许 = 以后直接做。默认取中间那档，让「用插件 / 让 AI 干活」
 *    不必先去设置里逐项打开，也绝不会在用户不知情时执行任何操作。
 *  - 删除 / 系统操作即使存储写成 [Access.Allow] 也会降级成 [Access.Ask]（不可静默）。
 *
 * 一条推论：默认值不能靠「界面初始为关」来体现，必须写在**数据层**这里。
 * 否则换个入口读出来的默认值又不一样（这个坑真的踩过：设置页显示关着，
 * 闸门却按 true 裁决）。
 *
 * ### 删除与系统操作永远不给「允许」
 * 它们是不可逆的：删掉的容器、清掉的数据恢复不回来。
 * 所以这一档只有「每次询问 / 拒绝」两种合法值，
 * 即使存储里被写成 [Access.Allow]（旧版本数据、手改配置），
 * [decisionFor] 也会把它降级成「每次询问」—— 不变量要由裁决处兜住，
 * 而不是指望每个写入方都记得。
 */
data class AgentPolicy(
    /** 读取你的数据：文件清单、正文、图片、日志、当前设置 */
    val read: Access = Access.Ask,
    /** 修改数据：改名、改设置（主题/壁纸/缩放）、写入内容 */
    val modify: Access = Access.Ask,
    /** 删除文件与系统级操作；只接受 [Access.Ask] / [Access.Deny] */
    val delete: Access = Access.Ask,
    /** 联网：搜索与读网页 */
    val search: Access = Access.Ask,
) {
    /**
     * 这个策略对某类动作的裁决档位。
     *
     * 顺序：**拒绝优先**。档位是 `Deny` 时不管别的什么标记，一律拒绝 ——
     * 「允许」是上限，不是「必须允许」。
     */
    fun decisionFor(actionClass: AiActionClass): Access =
        when (actionClass) {
            AiActionClass.READ_META, AiActionClass.READ_CONTENT -> read
            AiActionClass.SETTINGS, AiActionClass.WRITE_CONTENT -> modify
            // 不可逆：不允许静默执行
            AiActionClass.DELETE, AiActionClass.SYSTEM -> if (delete == Access.Allow) Access.Ask else delete
            AiActionClass.SEARCH -> search
            // 下载 = 联网 + 写库：取更严的那一项。
            // 「允许联网、拒绝修改」时下载被拒绝；两项都是允许时才算允许；
            // 任一项是「每次询问」就问一次 —— 两个开关拼出来的语义必须能一句话说清。
            AiActionClass.DOWNLOAD -> maxOf(search, modify)
            // 外发恒定拒绝：它必须每次明示目标主机，不是一个能一直打开的开关。
            AiActionClass.SEND_OUT -> Access.Deny
        }

    /** 这个策略下允许的动作类别（供界面展示「当前授权范围」用） */
    fun allows(actionClass: AiActionClass): Boolean = decisionFor(actionClass) != Access.Deny

    /**
     * 四档的裁决值，按**危险程度**从高到低排列。
     *
     * 设置页按这个顺序排：先让人看到「最坏能造成什么」，
     * 再往下是越来越无害的。反过来排会让删除落在最下面，
     * 用户滚到那里时已经点完上面三项了。
     */
    fun ordered(): List<Access> = listOf(delete, modify, search, read)

    /** 档位 */
    enum class Access {
        /** 允许：静默执行，不再弹确认 */
        Allow,

        /** 每次询问：执行前弹一张卡片，由用户当场决定 */
        Ask,

        /** 拒绝：这条路不存在，模型会收到一句拒绝理由 */
        Deny,
        ;

        companion object {
            /** 落库字符串 → 档位；认不出来的一律按「拒绝」（失败方向必须是关） */
            fun parse(raw: String?): Access = entries.firstOrNull { it.name == raw } ?: Deny
        }
    }
}
