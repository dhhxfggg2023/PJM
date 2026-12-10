package com.dhhxfggg.pjm.domain.reader

/**
 * 书籍加载的失败原因。
 *
 * ### 为什么要区分
 *
 * 合成一句「打不开」时，用户无法判断下一步该做什么：
 * - 文件坏了 —— 用户该重新下载；
 * - 格式不支持 —— 用户该换个应用；
 * - 有 DRM —— 换应用也没用，得找没加密的版本；
 * - 编码不认识 —— 用户该手动指定编码。
 *
 * 这四件事的下一步动作完全不同，说成一句话等于把判断的责任推给用户。
 *
 * PDF 页已经这么做了（区分「加密」与「损坏」，见 PdfViewerScreen），
 * 阅读器此前只有一句 `reader_load_failed`。
 */
enum class BookLoadFailure {
    /** 扩展名不在支持的书籍格式里 */
    UNSUPPORTED_FORMAT,

    /** 文件读不出来（不存在、无权限、IO 失败） */
    FILE_UNREADABLE,

    /** 文件在，但内容损坏或结构不符合该格式 */
    CORRUPTED,

    /** EPUB 带 DRM 保护：需要解密，本应用不解密 */
    DRM_PROTECTED,

    /** 固定版式 EPUB（pre-paginated）：排版模型与本应用不匹配 */
    FIXED_LAYOUT,

    /** 文本解码失败（不是有效的 UTF-8 / GB18030 等） */
    DECODE_FAILED,
}

/**
 * 加载结果：成功带一本书，失败带一个原因。
 *
 * 用 sealed class 而不是 `BookDocument?`：
 * `null` 表达不了「为什么失败」，而失败原因直接决定界面上给什么动作。
 */
sealed interface BookLoadResult {
    data class Success(
        val book: BookDocument,
    ) : BookLoadResult

    data class Failure(
        val reason: BookLoadFailure,
    ) : BookLoadResult
}
