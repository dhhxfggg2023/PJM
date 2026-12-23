package com.dhhxfggg.pjm.domain.ai.embedding

/**
 * 向量请求失败的**类型化原因**。
 *
 * 领域层不持有界面文案：这里只说明"哪一步失败了、带什么技术参数"，
 * 真正的用户文案由界面层按当前语言从字符串资源取（见 `ui/screen/EmbeddingErrorText.kt`）。
 */
sealed interface EmbeddingFailure {
    /** 服务地址为空 */
    data object BlankBaseUrl : EmbeddingFailure

    /** 模型名为空 */
    data object BlankModel : EmbeddingFailure

    /** 服务端返回了非 2xx */
    data class Http(
        val code: Int,
    ) : EmbeddingFailure

    /** 响应不是可解析的 data[].embedding 结构 */
    data object Unparseable : EmbeddingFailure

    /** 返回的向量条数与请求的文本条数不一致 */
    data class CountMismatch(
        val expected: Int,
        val actual: Int,
    ) : EmbeddingFailure

    /** 同一批里出现了不同长度的向量：拼进同一索引会得到无意义的相似度 */
    data object DimensionMismatch : EmbeddingFailure

    /** 网络异常；[detail] 是底层异常信息（技术细节，不翻译） */
    data class Network(
        val detail: String,
    ) : EmbeddingFailure

    /** 建索引时其他未预期的异常；[detail] 可能为空 */
    data class Unexpected(
        val detail: String,
    ) : EmbeddingFailure
}

/**
 * 建立/补齐语义索引失败的原因。
 *
 * 与 [EmbeddingFailure] 分开：建索引在调向量服务之前还可能因为"没选服务与模型"
 * 或"返回条数对不上"而失败，这两类不是 [EmbeddingClient] 单次请求的问题。
 */
sealed interface SemanticFailure {
    /** 向量服务或模型未配置 */
    data object NotConfigured : SemanticFailure

    /** 调向量服务失败 */
    data class Embed(
        val cause: EmbeddingFailure,
    ) : SemanticFailure

    /** 建索引时返回的向量数量与待索引文本数量不一致 */
    data object VectorCountMismatch : SemanticFailure

    /** ViewModel 捕获到的未预期异常 */
    data class Unexpected(
        val detail: String,
    ) : SemanticFailure
}
