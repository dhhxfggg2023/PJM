package com.dhhxfggg.pjm.ui.component

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.dhhxfggg.pjm.domain.util.UiText
import java.util.Locale

/**
 * Compose 环境解析 [UiText]：资源 id 由 Compose 的 [stringResource] 按当前语言解析，
 * 领域模型本身保持纯 Kotlin/Android，不依赖 Compose 运行时。
 * 嵌套片段用普通 for 循环展开（@Composable 调用不能出现在非 inline lambda 里）。
 */
@Composable
fun UiText.asString(): String {
    when (this) {
        is UiText.DynamicString -> return value
        is UiText.StringResource -> {
            val formatted = ArrayList<Any>(argList.size)
            for (arg in argList) formatted.add(if (arg is UiText) arg.asString() else arg)
            return stringResource(resId, *formatted.toTypedArray())
        }
        is UiText.Template -> {
            val rendered = ArrayList<String>(paramList.size)
            for (param in paramList) {
                rendered.add(
                    when (param) {
                        is UiText.Param.Literal -> param.value
                        is UiText.Param.Number -> String.format(Locale.ROOT, "%d", param.value)
                        is UiText.Param.Nested -> param.text.asString()
                    },
                )
            }
            return fillTemplate(paramList, stringResource(resId), rendered)
        }
        is UiText.Concat -> {
            val sb = StringBuilder()
            for (part in parts) sb.append(part.asString())
            return sb.toString()
        }
        is UiText.Clamp -> return inner.asString().take(maxChars)
        is UiText.Join -> {
            val sep = stringResource(separatorRes)
            val sb = StringBuilder()
            items.forEachIndexed { index, item ->
                if (index > 0) sb.append(sep)
                sb.append(item)
            }
            return sb.toString()
        }
    }
}

private fun fillTemplate(
    params: List<UiText.Param>,
    template: String,
    rendered: List<String>,
): String {
    var out = template
    params.indices.forEach { index ->
        val prefix = "%" + (index + 1) + "$"
        val placeholder = Regex(Regex.escape(prefix) + "[sd]").find(out)
        if (placeholder != null) {
            out = out.replaceRange(placeholder.range, rendered[index])
        }
    }
    return out
}
