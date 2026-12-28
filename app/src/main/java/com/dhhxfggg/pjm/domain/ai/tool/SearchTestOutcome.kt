package com.dhhxfggg.pjm.domain.ai.tool

/** 联网搜索连通性自检的类型化结果；展示文案与颜色由 UI 层按类型映射。 */
sealed interface SearchTestOutcome {
    /** 配置不完整（开关未开、未选服务或缺 Key / 地址） */
    data object NotConfigured : SearchTestOutcome

    /** `web_search` 工具未注册或类型不符 */
    data object Unavailable : SearchTestOutcome

    /** 最小请求成功并解析到结果 */
    data class Success(
        val providerTitle: String,
        val hitCount: Int,
    ) : SearchTestOutcome

    /** 请求或解析失败；[reason] 只作展示说明，不作为分支依据 */
    data class Failure(
        val reason: String,
    ) : SearchTestOutcome
}
