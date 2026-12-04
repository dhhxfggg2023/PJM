package com.dhhxfggg.pjm.domain.util

/**
 * LRC 歌词解析。
 *
 * 单独成文件而不是留在音频页里：歌词的**查找**（要按库内显示名去匹配同名 .lrc）
 * 与**解析**是两件事 —— 查找要查库，解析是纯字符串处理。
 * 放在同一处会让「读库」与「解析」互相牵扯，两边都改不动。
 */
object LrcParser {
    /** LRC 时间标签：[mm:ss.xx] 与 [mm:ss:xx] 都认 */
    private val LRC_TAG = Regex("\\[(\\d{1,2}):(\\d{2})(?:[.:](\\d{1,3}))?\\]")

    /**
     * 解析 LRC 文本。
     *
     * 同一行有多个时间标签时按每个时间各算一行（副歌重复段就是这么写的）。
     * 没有时间标签的行被跳过 —— 它们是 LRC 里的注释或元信息。
     *
     * @return 按时间升序排列的 (时间毫秒, 歌词) 列表
     */
    fun parse(raw: String): List<Pair<Long, String>> {
        val out = mutableListOf<Pair<Long, String>>()
        raw.lineSequence().forEach { line ->
            val matches = LRC_TAG.findAll(line).toList()
            if (matches.isEmpty()) return@forEach
            val text = line.replace(LRC_TAG, "").trim()
            if (text.isEmpty()) return@forEach
            matches.forEach { match ->
                val minutes = match.groupValues[1].toLongOrNull() ?: 0L
                val seconds = match.groupValues[2].toLongOrNull() ?: 0L
                val frac = match.groupValues[3]
                val millis =
                    when (frac.length) {
                        0 -> 0L
                        1 -> frac.toLongOrNull()?.times(100) ?: 0L
                        2 -> frac.toLongOrNull()?.times(10) ?: 0L
                        else -> frac.toLongOrNull() ?: 0L
                    }
                out.add((minutes * 60_000L + seconds * 1000L + millis) to text)
            }
        }
        return out.sortedBy { it.first }
    }
}
