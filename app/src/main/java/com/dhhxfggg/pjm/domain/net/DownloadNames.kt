package com.dhhxfggg.pjm.domain.net

import okhttp3.HttpUrl

/**
 * 给下载下来的东西取一个**能直接用**的文件名。
 *
 * ### 为什么值得单独一个对象
 * 文件名不是小事：资源柜按扩展名分分类，阅读器按扩展名选解析器。
 * 名字取错（比如把「书.epub」存成「download」）的结果不是显示难看，
 * 而是**入库后再也打不开**。三种来源都要认，且必须能单独测：
 *  - HTTP 头的 Content-Disposition（服务端最权威的说法）；
 *  - 地址最后一段（多数静态站点只有这个）；
 *  - 都没有时返回 null，由调用方自己起名。
 *
 * ### 为什么必须消毒
 * 这个名字会拼进文件系统路径。服务端（或用户粘的地址）能塞进来
 * 「../../databases/pjm_app_database」这种东西 —— 不消毒就是把写文件的位置交给远端。
 */
object DownloadNames {
    /** 文件名长度上限。主流文件系统是 255 字节，这里按字符留足余量 */
    const val MAX_NAME_CHARS = 120

    /** 文件系统与 shell 里会出问题的字符 */
    private const val FORBIDDEN = ":*?\"<>|"

    /**
     * 依次尝试：Content-Disposition → 地址末段。
     *
     * @return 消毒后的名字；都取不到时为 null
     */
    fun suggest(
        url: HttpUrl,
        disposition: String?,
    ): String? = fromDisposition(disposition) ?: fromUrl(url)

    /**
     * 从 Content-Disposition 里取文件名。
     *
     * 两种写法都要认：
     *  - filename*=UTF-8''%E4%B8%AD.txt —— RFC 5987，中文名基本都是这个；
     *  - filename="a.txt"（带不带引号都有）。
     */
    fun fromDisposition(header: String?): String? {
        val raw = header?.trim().orEmpty()
        if (raw.isEmpty()) return null
        // 先找 filename*（带编码声明的那一种），它优先级更高
        val extended = paramValue(raw, "filename*")
        if (extended != null) {
            // 形如 UTF-8''name%20with%20spaces：编码声明后面才是值
            val value = extended.substringAfter("''", extended)
            return sanitize(percentDecode(value))
        }
        val plain = paramValue(raw, "filename")
        return if (plain != null) sanitize(plain) else null
    }

    /** 地址最后一段；以 / 结尾的地址没有文件名 */
    fun fromUrl(url: HttpUrl): String? {
        val segment = url.pathSegments.lastOrNull() ?: return null
        val last = segment.trim()
        if (last.isEmpty()) return null
        return sanitize(last)
    }

    /**
     * 消毒：只留一个纯文件名。
     *
     * 规则按「宁可改名，不可写错位置」定：
     *  1. 只取最后一段（去掉路径）；
     *  2. 去掉控制字符与文件系统保留字符；
     *  3. 去掉首尾的空格与点（Windows 不允许以点结尾，而首部的点是隐藏文件）；
     *  4. 空名字、单个点、两个点一律视为无效；
     *  5. 过长时保留扩展名截断。
     */
    fun sanitize(raw: String): String? {
        val base = raw.substringAfterLast('/').substringAfterLast('\\')
        val cleaned =
            base
                .map { ch -> if (ch.code < 0x20 || ch in FORBIDDEN) '_' else ch }
                .joinToString("")
                .trim()
                .trim('.')
                .trim()
        if (cleaned.isEmpty()) return null
        if (cleaned.length <= MAX_NAME_CHARS) return cleaned
        // 截断时保住扩展名：分不清文件类型比名字被截更难用
        val dot = cleaned.lastIndexOf('.')
        val ext = if (dot > 0 && cleaned.length - dot <= 16) cleaned.substring(dot) else ""
        val head = cleaned.take((MAX_NAME_CHARS - ext.length).coerceAtLeast(1))
        return head + ext
    }

    /**
     * 取 name=value 形式参数的值（去引号）。
     *
     * 不用正则：文件名里出现引号、分号、等号都是合法的，
     * 正则一贪婪就会把后面的参数吞进来。
     */
    private fun paramValue(
        header: String,
        name: String,
    ): String? {
        val lower = header.lowercase()
        var from = 0
        while (true) {
            val at = lower.indexOf(name, from)
            if (at < 0) return null
            from = at + name.length
            // 必须是独立参数：前面是开头或分号/空格/逗号，后面紧跟等号
            val before = header.getOrNull(at - 1)
            val after = header.getOrNull(at + name.length)
            if (before != null && before != ';' && before != ' ' && before != ',') continue
            if (after != '=') continue
            val raw = header.substring(at + name.length + 1).trim()
            if (raw.startsWith("\"")) {
                val end = raw.indexOf('"', 1)
                return if (end > 0) raw.substring(1, end) else raw.drop(1)
            }
            // 无引号：到分号或行尾为止
            return raw.substringBefore(';').trim()
        }
    }

    /**
     * RFC 3987 的百分号解码。
     *
     * 不用 URLDecoder：它把加号当成空格，而文件名里的加号就是加号。
     */
    private fun percentDecode(input: String): String {
        if ('%' !in input) return input
        val out = StringBuilder(input.length)
        val bytes = java.io.ByteArrayOutputStream()
        var i = 0

        fun flush() {
            if (bytes.size() > 0) {
                out.append(String(bytes.toByteArray(), Charsets.UTF_8))
                bytes.reset()
            }
        }
        while (i < input.length) {
            val c = input[i]
            val high = input.getOrNull(i + 1)?.digitToIntOrNull(16)
            val low = input.getOrNull(i + 2)?.digitToIntOrNull(16)
            if (c == '%' && high != null && low != null) {
                bytes.write(high * 16 + low)
                i += 3
            } else {
                flush()
                out.append(c)
                i++
            }
        }
        flush()
        return out.toString()
    }
}
