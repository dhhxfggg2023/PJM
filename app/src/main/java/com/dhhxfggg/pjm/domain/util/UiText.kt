package com.dhhxfggg.pjm.domain.util

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import java.util.Locale

/**
 * 可在 Compose 与非 Compose 环境解析的界面文本：资源 id 交给调用方在正确的 Context 下解析。
 *
 * 领域层只产出它，不直接持有 Context，也不提前拼好某一种语言的句子；
 * 界面侧用 [asString] 取到当前语言的最终文案。
 *
 * 五种形态：
 *  - [DynamicString]：已经是最终文案（服务端原文、异常信息、用户输入……）原样显示；
 *  - [StringResource]：一条字符串资源及其参数，解析时才取当前语言；
 *  - [Template]：资源模板 + 原始参数（字符串 / 数字 / 嵌套 [UiText]），
 *    解析时逐参数代入。用于「服务返回 400：<服务端原文>」这类原文来自外部、
 *    而模板属于宿主文案的场景 —— 外部原文里的 % 不会被当作格式符；
 *  - [Concat]：按顺序拼几段 [UiText]（分隔符本身也可以是一条字符串资源）；
 *  - [Clamp]：把另一段文本解析后截到指定字符数。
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
    ) : UiText() {
        val argList: List<Any> = args.toList()

        override fun equals(other: Any?): Boolean = other is StringResource && resId == other.resId && argList == other.argList

        override fun hashCode(): Int = 31 * resId + argList.hashCode()
    }

    /**
     * 资源模板 + 原始参数；解析时按占位符编号代入。
     *
     * @property params 依次对应模板里的 %1$...、%2$...（从 1 开始连续）
     */
    class Template(
        @StringRes val resId: Int,
        vararg val params: Param,
    ) : UiText() {
        val paramList: List<Param> = params.toList()

        override fun equals(other: Any?): Boolean = other is Template && resId == other.resId && paramList == other.paramList

        override fun hashCode(): Int = 31 * resId + paramList.hashCode()
    }

    /** 依次拼接若干段文本；[parts] 里的 [UiText] 各自按当前语言解析 */
    class Concat(
        vararg val parts: UiText,
    ) : UiText() {
        val partList: List<UiText> = parts.toList()

        override fun equals(other: Any?): Boolean = other is Concat && partList == other.partList

        override fun hashCode(): Int = partList.hashCode()
    }

    /** 解析后截断到 [maxChars] 个字符（用于「只能占这么长的位置」的摘要，如审批卡目标） */
    class Clamp(
        val inner: UiText,
        val maxChars: Int,
    ) : UiText() {
        override fun equals(other: Any?): Boolean = other is Clamp && inner == other.inner && maxChars == other.maxChars

        override fun hashCode(): Int = 31 * inner.hashCode() + maxChars
    }

    /**
     * 把若干外部条目（主机名、ID 等原始数据）用一条**本地化分隔符资源**连接起来。
     * 分隔符按当前语言取（中文「、」/ 英文 ", "），条目本身不翻译。
     */
    class Join(
        items: List<String>,
        @StringRes val separatorRes: Int,
    ) : UiText() {
        val items: List<String> = items.toList()

        override fun equals(other: Any?): Boolean = other is Join && items == other.items && separatorRes == other.separatorRes

        override fun hashCode(): Int = 31 * items.hashCode() + separatorRes
    }

    /** [Template] 的一个原始参数 / [StringResource] 里允许嵌套的本地化片段 */
    sealed interface Param {
        /** 原样作为字符串代入；不做格式化、不解释 % */
        data class Literal(
            val value: String,
        ) : Param

        /** 作为整数代入（模板对应位置必须是 %n$d） */
        data class Number(
            val value: Int,
        ) : Param

        /** 嵌套的另一段界面文本，解析时先按当前语言定稿 */
        data class Nested(
            val text: UiText,
        ) : Param
    }

    /**
     * Compose 环境中解析为字符串。
     *
     * 嵌套片段用普通 for 循环展开（@Composable 调用不能出现在非 inline lambda 里）。
     */
    @Composable
    fun asString(): String {
        when (this) {
            is DynamicString -> return value
            is StringResource -> {
                val formatted = ArrayList<Any>(argList.size)
                for (arg in argList) formatted.add(if (arg is UiText) arg.asString() else arg)
                return stringResource(resId, *formatted.toTypedArray())
            }
            is Template -> {
                val rendered = ArrayList<String>(paramList.size)
                for (param in paramList) {
                    rendered.add(
                        when (param) {
                            is Param.Literal -> param.value
                            is Param.Number -> String.format(Locale.ROOT, "%d", param.value)
                            is Param.Nested -> param.text.asString()
                        },
                    )
                }
                return fillTemplate(paramList, stringResource(resId), rendered)
            }
            is Concat -> {
                val sb = StringBuilder()
                for (part in parts) sb.append(part.asString())
                return sb.toString()
            }
            is Clamp -> return inner.asString().take(maxChars)
            is Join -> {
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

    /** 非 Compose 环境中解析为字符串（调用方传入按当前语言配置的 Context） */
    fun asString(context: Context): String {
        when (this) {
            is DynamicString -> return value
            is StringResource -> {
                val formatted = ArrayList<Any>(argList.size)
                for (arg in argList) formatted.add(if (arg is UiText) arg.asString(context) else arg)
                return context.getString(resId, *formatted.toTypedArray())
            }
            is Template -> {
                val rendered = ArrayList<String>(paramList.size)
                for (param in paramList) {
                    rendered.add(
                        when (param) {
                            is Param.Literal -> param.value
                            is Param.Number -> String.format(Locale.ROOT, "%d", param.value)
                            is Param.Nested -> param.text.asString(context)
                        },
                    )
                }
                return fillTemplate(paramList, context.getString(resId), rendered)
            }
            is Concat -> {
                val sb = StringBuilder()
                for (part in parts) sb.append(part.asString(context))
                return sb.toString()
            }
            is Clamp -> return inner.asString(context).take(maxChars)
            is Join -> return items.joinToString(context.getString(separatorRes))
        }
    }

    /** 把已解析的参数值按 %n$s / %n$d 的编号代入模板；参数值里的 % 与 $ 不会被再次解释 */
    private fun fillTemplate(
        params: List<Param>,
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
}
