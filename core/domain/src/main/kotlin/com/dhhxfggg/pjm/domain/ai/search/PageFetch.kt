package com.dhhxfggg.pjm.domain.ai.search

/**
 * 一次「按 URL 取正文」的结果。
 * 刻意不在这里写用户能读的整句话：模型工具要完整说明，知识库导入走 strings.xml（还有英文）。
 * 这里只给稳定分类（[Failure.reason]）与技术细节（detail）。
 */
sealed interface PageFetch {
    /** 拿到正文。[title] 可能为空；[provider] 为 null 表示是应用自己直连抓的 */
    data class Success(
        val title: String,
        val content: String,
        val provider: SearchProvider?,
    ) : PageFetch

    data class Failure(
        val reason: Reason,
        val detail: String? = null,
    ) : PageFetch {
        enum class Reason {
            NOT_CONFIGURED,
            HTTP,
            EMPTY,
            NETWORK,
            TOO_LARGE,
        }
    }
}
