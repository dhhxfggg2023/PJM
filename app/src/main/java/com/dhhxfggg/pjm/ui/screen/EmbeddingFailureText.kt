package com.dhhxfggg.pjm.ui.screen

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.embedding.EmbeddingFailure
import com.dhhxfggg.pjm.domain.ai.embedding.SemanticFailure

/**
 * 把向量请求/建索引的**类型化失败原因**翻译成当前语言的文案。
 *
 * 领域层（[EmbeddingFailure]、[SemanticFailure]）不持有界面文案；
 * 这里集中做唯一一次映射，弹窗的"测试"与页面的"建立索引失败"共用同一份。
 */
@Composable
internal fun embeddingFailureText(failure: EmbeddingFailure): String =
    when (failure) {
        EmbeddingFailure.BlankBaseUrl -> stringResource(R.string.ai_embedding_fail_blank_base_url)
        EmbeddingFailure.BlankModel -> stringResource(R.string.ai_embedding_fail_blank_model)
        is EmbeddingFailure.Http -> stringResource(R.string.ai_embedding_fail_http, failure.code)
        EmbeddingFailure.Unparseable -> stringResource(R.string.ai_embedding_fail_unparseable)
        is EmbeddingFailure.CountMismatch -> stringResource(R.string.ai_embedding_fail_count_mismatch, failure.expected, failure.actual)
        EmbeddingFailure.DimensionMismatch -> stringResource(R.string.ai_embedding_fail_dimension_mismatch)
        is EmbeddingFailure.Network -> stringResource(R.string.ai_embedding_fail_technical_detail, failure.detail)
        is EmbeddingFailure.Unexpected -> stringResource(R.string.ai_embedding_fail_technical_detail, failure.detail)
    }

/** 建索引失败原因的界面文案；见 [embeddingFailureText] */
@Composable
internal fun semanticFailureText(failure: SemanticFailure): String =
    when (failure) {
        SemanticFailure.NotConfigured -> stringResource(R.string.ai_embedding_fail_not_configured)
        is SemanticFailure.Embed -> embeddingFailureText(failure.cause)
        SemanticFailure.VectorCountMismatch -> stringResource(R.string.ai_embedding_fail_vector_count_mismatch)
        is SemanticFailure.Unexpected -> stringResource(R.string.ai_embedding_fail_technical_detail, failure.detail)
    }
