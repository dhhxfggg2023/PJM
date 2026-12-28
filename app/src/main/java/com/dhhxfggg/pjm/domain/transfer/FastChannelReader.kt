package com.dhhxfggg.pjm.domain.transfer

/** 快速通道（8789 裸 TCP）的字节级读取器；抽成独立类便于单测（#260）。两条硬性约定：
 * 1. 响应头按字节读（中文 UTF-8 字节数>字符数，按字符读会卡到超时）；
 * 2. body 必须按字节读满 Content-Length（少读一字节下个请求就当残留字节是响应头，协议错位）。 */
internal class FastChannelReader(
    private val input: java.io.InputStream,
) {
    /**
     * 读一行 ASCII 响应头（每字符对应一字节）。
     *
     * @return 去掉结尾 CRLF 的一行；流已结束且没有读到任何字符时返回 null；
     *   流已结束但读到过部分内容时返回已读到的内容（不丢弃）。
     */
    fun readAsciiLine(): String? {
        val sb = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\r'.code) {
                // 行尾是 CRLF：吃掉 LF
                input.read()
                return sb.toString()
            }
            sb.append(c.toChar())
        }
    }

    /**
     * 按字节精确读满 len 字节。
     *
     * @return 实际读到的字节数（小于 len 表示对端提前断开）
     */
    fun readFully(
        buffer: ByteArray,
        len: Int,
    ): Int {
        var read = 0
        while (read < len) {
            val n = input.read(buffer, read, len - read)
            if (n <= 0) break
            read += n
        }
        return read
    }
}
