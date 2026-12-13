package com.dhhxfggg.pjm.domain.ai.knowledge

/**
 * 一份资料能收进去的上限。
 *
 * ### 为什么必须有上限
 * 检索是**每轮都在本机跑**的：一次提问要把所有启用资料的每一块都切词算分。
 * 一份 500 万字的书切出 1 万块，每轮光切词就要几百毫秒，还会把整本正文常驻内存 ——
 * 用户只会感觉到「开了知识库之后聊天变卡」，却找不到原因。
 *
 * 40 万字大约是一本 400 页的书，或 400 篇长文。超过就截断，并在界面上标明
 * 「已截断」：宁可少收一点、说清楚，也不要收进去之后每轮都变慢。
 */
object KnowledgeLimits {
    /** 单份资料的字符上限（截断而不是拒绝：大半本书也比什么都没有有用） */
    const val MAX_CHARS = 400_000

    /** 导入时允许读入的源文件字节上限（防手滑选到一个几百 MB 的视频） */
    const val MAX_FILE_BYTES = 64L * 1024 * 1024
}

/** 一次导入的结果 */
sealed interface KnowledgeImportOutcome {
    /**
     * 成功：已经落库。
     *
     * [truncated] 为 true 表示原文超过 [KnowledgeLimits.MAX_CHARS]，
     * 只收进了前一部分 —— 必须让用户知道，否则他会以为整本书都在这儿。
     */
    data class Success(
        val doc: KnowledgeDoc,
        val truncated: Boolean,
    ) : KnowledgeImportOutcome

    /**
     * 失败。
     *
     * [reason] 决定界面上说哪句话；[detail] 是可选的补充（扩展名、HTTP 状态、异常消息），
     * 只用于**说明得更具体**，不作为分支依据。
     */
    data class Failure(
        val reason: KnowledgeImportFailure,
        val detail: String? = null,
    ) : KnowledgeImportOutcome
}

/** 导入失败的分类。每一种对应界面上一句**能指导下一步**的话 */
enum class KnowledgeImportFailure {
    /** 链接不是公网 http/https（含内网/本机地址） */
    BAD_URL,

    /** 格式读不出正文（PDF、旧版 doc、压缩包等） */
    UNSUPPORTED_FORMAT,

    /** EPUB 带 DRM：本应用解不开，换应用也未必能开 */
    DRM,

    /** 固定版式（扫描/按页排版）：按可重排文本处理会得到一堆乱序文字 */
    FIXED_LAYOUT,

    /** 文件损坏，或内容与扩展名不符 */
    CORRUPTED,

    /** 解析成功但一个字都没抽出来 */
    EMPTY,

    /** 文件打不开、读不了 */
    UNREADABLE,

    /** 源文件超过 [KnowledgeLimits.MAX_FILE_BYTES] */
    TOO_LARGE,

    /** 抓取网页失败（断网、超时、站点拒绝、服务端报错） */
    NETWORK,
}

/**
 * 导入时的文本规整。
 *
 * 两件事的**唯一实现**：把段落列表拼成资料正文、把超长正文截到上限。
 * 文件导入与网页导入都必须走这里 —— 两边各写一份的话，
 * 「多长算太长」「截在哪里」迟早在两条路径上分叉。
 */
object KnowledgeText {
    /** 段落之间空一行：切块正是按空行分段聚合的，用单换行会把整篇糊成一块 */
    fun of(paragraphs: List<String>): String = paragraphs.joinToString("\n\n").trim()

    /**
     * 截到上限。
     *
     * 尽量切在**段落边界**上：从 max 往前找最近的换行，找不到才硬切。
     * 拦腰砍断一句话的影响不只是难看 —— 后半句会变成一块孤立的文字，
     * 检索命中它时模型看到的是半句话。
     *
     * @return 正文（已 trim）与「是否发生了截断」
     */
    fun clamp(
        text: String,
        max: Int = KnowledgeLimits.MAX_CHARS,
    ): Pair<String, Boolean> {
        val trimmed = text.trim()
        if (trimmed.length <= max) return trimmed to false
        // 只接受离上限不太远的换行：否则为了凑段落边界会把内容砍掉一大截
        val boundary = trimmed.lastIndexOf('\n', max)
        val cut = if (boundary > max - 2_000) boundary else max
        return trimmed.substring(0, cut.coerceAtLeast(1)).trim() to true
    }
}
