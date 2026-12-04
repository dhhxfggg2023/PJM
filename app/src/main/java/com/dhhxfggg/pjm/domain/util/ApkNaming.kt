package com.dhhxfggg.pjm.domain.util

/**
 * 备份已安装应用的命名规则，纯 Kotlin、无 Android 依赖，可直接单测。
 *
 * 应用名会直接变成资源柜里的物理文件名，须做非法字符清洗与长度截断。
 * 规则抽成纯函数才能用 JVM 单测覆盖，写进带 Context 的导出器就只能靠仪器化测试。
 */
object ApkNaming {
    /**
     * 单个文件名的长度上限（含 .apk）。
     *
     * 常见文件系统的单文件名上限是 255 字节，中文按 UTF-8 占 3 字节，全中文 120 字符
     * 为 360 字节仍安全。取 120 是为了列表能完整显示，而非贴着文件系统极限。
     */
    const val MAX_FILE_NAME_LENGTH = 120

    /** 应用名参与命名的最大长度：过长时先截应用名，保住版本号这个真正有区分度的部分 */
    private const val MAX_LABEL_LENGTH = 60

    /** 版本名参与命名的最大长度 */
    private const val MAX_VERSION_LENGTH = 24

    private const val APK_SUFFIX = ".apk"

    /**
     * Windows 与 Android 都不接受的字符（含路径分隔符与控制字符）。
     *
     * 只清 Windows 的一套不够：'/' 会把文件名变成子目录，控制字符在列表里不可见、
     * 分享时被转义成乱码。
     */
    private val ILLEGAL_CHARS = Regex("[\\\\/:*?\"<>|\\u0000-\\u001f\\u007f]")

    /**
     * 空白连折成一个空格：应用名里的换行与制表符在文件名中没有意义。
     * 必须先折空白再清非法字符，否则换行会先被替换成下划线。
     */
    private val WHITESPACE_RUN = Regex("\\s+")

    /**
     * 清洗成可用作单段文件名的字符串（不截断长度、不决定后缀）。
     *
     * 规则：空白折成单个空格；非法字符替换为 `_`；去掉开头的点（以点开头会被当作隐藏文件）
     * 与结尾的点、空格（Windows 会静默丢弃）；结果为空时退回 `app`。
     */
    fun sanitizeFileName(raw: String): String {
        val collapsed = raw.replace(WHITESPACE_RUN, " ")
        val cleaned = collapsed.replace(ILLEGAL_CHARS, "_").trim().trim('.', ' ')
        return cleaned.ifEmpty { "app" }
    }

    /**
     * 生成入库文件名（含 `.apk` 后缀），形如 `应用名_版本号.apk`。
     *
     * 版本段不能复用 [sanitizeFileName] 的空值兜底：版本号为空时整段不出现，
     * 而不是把占位符拼进去。
     */
    fun buildApkFileName(
        label: String,
        versionName: String?,
    ): String {
        val safeLabel = sanitizeFileName(label).take(MAX_LABEL_LENGTH)
        val safeVersion = sanitizeSegment(versionName.orEmpty()).take(MAX_VERSION_LENGTH)
        val stem =
            buildString {
                append(safeLabel)
                if (safeVersion.isNotEmpty()) append('_').append(safeVersion)
            }
        val maxStem = MAX_FILE_NAME_LENGTH - APK_SUFFIX.length
        val truncated = stem.take(maxStem).ifEmpty { "app" }
        return truncated + APK_SUFFIX
    }

    /** 清洗单个命名片段（版本号），空白或无内容时返回空串表示「这段不出现」 */
    private fun sanitizeSegment(raw: String): String {
        val collapsed = raw.replace(WHITESPACE_RUN, " ")
        return collapsed.replace(ILLEGAL_CHARS, "_").trim().trim('.', ' ')
    }
}
