package com.dhhxfggg.pjm.domain.ai

/**
 * 把服务端/网络异常翻译成用户可执行的一句话。
 *
 * 从 RemoteAiProvider 抽出：这段是纯映射，不需要 HTTP client 或配置；
 * 单独成文件后也能直接对着错误码做回归。
 */
internal object RemoteAiErrorMessages {
    fun serverMessage(
        code: Int,
        detail: String,
    ): String {
        val hint =
            when {
                code == 400 && detail.contains("tool", ignoreCase = true) ->
                    "这个模型可能不支持工具调用（已自动改用不带工具的请求再试）"
                code == 400 && detail.contains("max_completion_tokens", ignoreCase = true) ->
                    "服务不接受 max_tokens；已自动改用不带 max_tokens 的请求再试"
                code == 400 && detail.contains("reasoning_content", ignoreCase = true) ->
                    "网关要求把上一轮的推理过程（reasoning_content）原样回传；" +
                        "本轮已补齐，仍失败的话换一个非思考模型试"
                code == 400 && detail.contains("reasoning", ignoreCase = true) ->
                    "这个模型不支持所选思考强度，请在模型列表里改成「不指定」"
                code == 401 || code == 403 -> "API Key 无效或没有权限，请到设置里重新填写"
                code == 404 ->
                    "接口地址不对：填服务商给的 base_url（例如 https://api.deepseek.com），" +
                        "程序会接 /chat/completions；不要自行补 /v1，除非服务商明确要求"
                code == 413 -> "上下文太长，试试新建一个会话"
                code == 429 -> "请求太频繁或额度用完了"
                code in 500..599 -> "服务端出错了，稍后重试"
                else -> null
            }
        val body = detail.take(200)
        return buildString {
            append("服务返回 ")
            append(code)
            if (hint != null) {
                append("：")
                append(hint)
            }
            if (body.isNotBlank()) {
                if (hint == null) append("：") else append("（原文：")
                append(body)
                if (hint != null) append("）")
            }
        }
    }

    fun describeNetworkFailure(e: Exception): String =
        when (e) {
            is java.net.UnknownHostException -> "连不上服务器：域名解析失败，检查地址与网络"
            is java.net.SocketTimeoutException -> "连接超时：服务端没有响应"
            is javax.net.ssl.SSLException -> "HTTPS 握手失败：证书或代理有问题"
            is java.io.IOException -> "网络中断：" + (e.message ?: e.javaClass.simpleName)
            else -> e.message ?: e.javaClass.simpleName
        }
}
