package com.dhhxfggg.pjm.ui.viewmodel

import androidx.annotation.StringRes
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.AiEndReason

/**
 * 一轮回答结束后的补充说明（不是错误）。
 *
 * 状态里只放这个枚举、不放已经翻译好的字符串：文案属于界面，由界面按当前语言
 * `stringResource(titleRes)` 解析 —— 切换语言后直接重新渲染，不需要重建 ViewModel。
 * 只有「没有完整答案」的三类结局才有说明；正常完成、出错、用户取消走各自的路径，
 * 这里返回 null（[fromEndReason] 是唯一映射入口，纯函数可单测）。
 */
enum class ChatEndNote(
    @get:StringRes val titleRes: Int,
) {
    /** 模型把额度全花在思考上、正文为空 */
    REASONING_ONLY(R.string.chat_end_note_reasoning_only),

    /** 工具轮次用尽，被强制收尾 */
    MAX_STEPS(R.string.chat_end_note_max_steps),

    /** 流在中途断了，收到的只是半截回答 */
    TRUNCATED(R.string.chat_end_note_truncated),
    ;

    companion object {
        /** 把领域层的结束原因映射成尾行提示；没有补充说明的结局返回 null */
        fun fromEndReason(reason: AiEndReason): ChatEndNote? =
            when (reason) {
                AiEndReason.REASONING_ONLY -> REASONING_ONLY
                AiEndReason.MAX_STEPS -> MAX_STEPS
                AiEndReason.TRUNCATED -> TRUNCATED
                AiEndReason.COMPLETED,
                AiEndReason.ERROR,
                AiEndReason.CANCELLED,
                -> null
            }
    }
}
