package com.dhhxfggg.pjm.domain.transfer

enum class TransferErrorKind {
    CANCELLED,
    FATAL_AUTH,
    FATAL_DISK,
    FATAL_FORMAT,
    FATAL_REQUEST,
    TRANSIENT,
}

class TransferUploadException(
    val kind: TransferErrorKind,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * 把异常文本归类：区分「继续传剩下几万个文件也必然全部失败」的全局错误与「插回线就好」的瞬时断连。
 */
object TransferErrorPolicy {
    private val fatalKinds =
        setOf(
            TransferErrorKind.FATAL_AUTH,
            TransferErrorKind.FATAL_DISK,
            TransferErrorKind.FATAL_FORMAT,
            TransferErrorKind.FATAL_REQUEST,
        )

    fun classify(message: String?): TransferErrorKind {
        val raw = message.orEmpty()
        if (raw.isBlank()) return TransferErrorKind.TRANSIENT
        val lower = raw.lowercase()
        if (raw.contains("已取消") || lower.contains("cancelled") || lower.contains("canceled")) return TransferErrorKind.CANCELLED
        if (
            lower.contains("http 401") ||
            lower.contains("\"error\":\"auth") ||
            lower.contains("\"error\": \"auth") ||
            lower.contains("\"error\":\"auth\"") ||
            Regex("\"error\"\\s*:\\s*\"auth\"").containsMatchIn(raw) ||
            lower.contains("\"error\":\"auth\",") ||
            (lower.contains("auth") && (lower.contains("400") || lower.contains("401") || lower.contains("upgrade"))) ||
            raw.contains("回证无效") ||
            raw.contains("传输认证失败") ||
            raw.contains("认证失败")
        ) {
            return TransferErrorKind.FATAL_AUTH
        }
        if (lower.contains("fat32")) return TransferErrorKind.FATAL_FORMAT
        if (
            raw.contains("磁盘空间不足") ||
            raw.contains("空间不足") ||
            raw.contains("目标目录不可写") ||
            lower.contains("no space left")
        ) {
            return TransferErrorKind.FATAL_DISK
        }
        if (
            Regex("\"error\"\\s*:\\s*\"bad (category|date)\"").containsMatchIn(lower) ||
            raw.contains("分类不合法") ||
            raw.contains("日期不合法") ||
            raw.contains("文件名不合法")
        ) {
            return TransferErrorKind.FATAL_REQUEST
        }
        return TransferErrorKind.TRANSIENT
    }

    fun isFatalBatchError(kind: TransferErrorKind): Boolean = fatalKinds.contains(kind)

    fun describeAuthError(
        serverTimeHeader: String?,
        localNowMs: Long = System.currentTimeMillis(),
    ): String {
        val serverMs = serverTimeHeader?.trim()?.toLongOrNull()
        if (serverMs != null && kotlin.math.abs(serverMs - localNowMs) > TransferHmac.MAX_CLOCK_SKEW_MS) {
            val diffMin = kotlin.math.abs(serverMs - localNowMs) / 60_000L
            return "传输认证失败：电脑与手机系统时间相差超过 2 分钟（约差 $diffMin 分钟），请把两台设备的时间都调成自动同步后再试"
        }
        return "传输认证失败：电脑读取到的令牌与手机不一致，请在手机上开启传输服务后点「重新检测手机」"
    }
}
