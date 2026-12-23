package com.dhhxfggg.pjm.domain.ai

import androidx.annotation.StringRes
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.util.UiText
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * AI 调用链路（提供方 → 注册表 → 聊天编排）的失败/不可用原因**工厂**。
 *
 * 只在这里把「宿主产生的原因」映射成 [UiText]（字符串资源 / 资源模板 + 原始参数），
 * 领域层不再拼中文句子；界面按当前语言调用 [UiText.asString] 解析，切换语言后随之变化。
 * 服务端/插件返回的原文、底层异常信息作为外部数据原样透传（[UiText.DynamicString] 或模板参数），
 * 模板按 %n$s / %n$d 逐参数代入，原文里的 % 不会被当作格式符。
 *
 * 纯 Kotlin（只依赖资源 id 常量），JVM 单测可以把资源 id 当作整数断言映射关系。
 */
object AiFailureMessages {
    /** [UiText.Template] 参数简写 */
    fun lit(value: String): UiText.Param = UiText.Param.Literal(value)

    fun num(value: Int): UiText.Param = UiText.Param.Number(value)

    fun nested(text: UiText): UiText.Param = UiText.Param.Nested(text)

    /** 已经是外部原文（不翻译） */
    fun raw(value: String): UiText = UiText.DynamicString(value)

    /** 把资源模板与原始参数组合；参数按顺序代入，原文不会被二次格式化 */
    fun template(
        @StringRes id: Int,
        vararg params: UiText.Param,
    ): UiText = UiText.Template(id, *params)

    fun str(
        @StringRes id: Int,
    ): UiText = UiText.StringResource(id)

    /** 提供方默认的「不支持流式输出」 */
    fun streamUnsupported(): UiText = str(R.string.ai_err_stream_unsupported)

    /**
     * 一次调用失败的原因：拿到了服务端错误就按状态码解释，否则按异常类型解释。
     *
     * @param code 服务端 HTTP 状态码；0 表示没有响应码（网络层失败）
     * @param detail 服务端原文（技术细节，截断到 200 字）
     * @param error 网络/未知异常；与 [code] 二选一
     */
    fun callFailed(
        code: Int,
        detail: String = "",
        error: Throwable? = null,
    ): UiText {
        if (code > 0) return serverMessage(code, detail)
        if (error != null) return describeNetworkFailure(error)
        return str(R.string.ai_err_connect_failed)
    }

    /** 服务端 HTTP 错误 → 提示 + 原文；文案与旧 RemoteAiErrorMessages 逐字一致 */
    fun serverMessage(
        code: Int,
        detail: String,
    ): UiText {
        val body = detail.take(200)
        val hint: UiText? =
            when {
                code == 400 && detail.contains("tool", ignoreCase = true) -> str(R.string.ai_err_http_400_tools)
                code == 400 && detail.contains("max_completion_tokens", ignoreCase = true) -> str(R.string.ai_err_http_400_max_tokens)
                code == 400 && detail.contains("reasoning_content", ignoreCase = true) -> str(R.string.ai_err_http_400_reasoning_content)
                code == 400 && detail.contains("reasoning", ignoreCase = true) -> str(R.string.ai_err_http_400_reasoning_effort)
                code == 401 || code == 403 -> str(R.string.ai_err_http_unauthorized)
                code == 404 -> str(R.string.ai_err_http_not_found)
                code == 413 -> str(R.string.ai_err_http_too_large)
                code == 429 -> str(R.string.ai_err_http_rate_limited)
                code in 500..599 -> str(R.string.ai_err_http_server_error)
                else -> null
            }
        return when {
            hint == null && body.isBlank() -> template(R.string.ai_err_http_code_only, num(code))
            hint == null -> template(R.string.ai_err_http_detail, num(code), lit(body))
            body.isBlank() -> template(R.string.ai_err_http_with_hint, num(code), nested(hint))
            else -> template(R.string.ai_err_http_with_hint_detail, num(code), nested(hint), lit(body))
        }
    }

    /** 网络异常 → 可执行的一句话；未知异常原样透传 message */
    fun describeNetworkFailure(e: Throwable): UiText =
        when (e) {
            is UnknownHostException -> str(R.string.ai_err_net_unknown_host)
            is SocketTimeoutException -> str(R.string.ai_err_net_timeout)
            is SSLException -> str(R.string.ai_err_net_ssl)
            is IOException -> template(R.string.ai_err_net_interrupted, lit(e.message ?: e.javaClass.simpleName))
            else -> raw(e.message ?: e.javaClass.simpleName)
        }
}
