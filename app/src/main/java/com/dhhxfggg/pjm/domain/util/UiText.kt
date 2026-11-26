package com.dhhxfggg.pjm.domain.util

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

/**
 * 可在 Compose 与非 Compose 环境解析的界面文本：资源 id 交给调用方在正确的 Context 下解析。
 *
 * 领域层只产出它，不直接持有 Context；界面侧用 [asString] 取到最终文案。
 */
sealed class UiText {
    /** 已经是最终文案的文本 */
    data class DynamicString(
        val value: String,
    ) : UiText()

    /** 字符串资源及其格式化参数，解析时机由调用方决定 */
    class StringResource(
        @StringRes val resId: Int,
        vararg val args: Any,
    ) : UiText()

    /** Compose 环境中解析为字符串 */
    @Composable
    fun asString(): String =
        when (this) {
            is DynamicString -> value
            is StringResource -> stringResource(resId, *args)
        }

    /** 非 Compose 环境中解析为字符串 */
    fun asString(context: Context): String =
        when (this) {
            is DynamicString -> value
            is StringResource -> context.getString(resId, *args)
        }
}
