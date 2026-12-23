package com.dhhxfggg.pjm.domain.ai

/**
 * 本地检索用的切词：中文 bigram + 英文/数字单词。
 *
 * 记忆召回与知识库检索共用同一套切词 —— 两处各写一份，
 * 迟早在"什么算命中"上分叉，而用户看到的是"有时找得到有时找不到"。
 */
object SearchTokens {
    fun of(text: String): Set<String> {
        if (text.isEmpty()) return emptySet()
        val tokens = HashSet<String>()
        val cjk = StringBuilder()
        val ascii = StringBuilder()

        fun flushCjk() {
            if (cjk.length == 1) {
                tokens.add(cjk.toString())
            } else {
                for (i in 0 until cjk.length - 1) tokens.add(cjk.substring(i, i + 2))
            }
            cjk.setLength(0)
        }

        fun flushAscii() {
            if (ascii.length >= 2) tokens.add(ascii.toString().lowercase())
            ascii.setLength(0)
        }

        for (ch in text) {
            when {
                ch.code >= 0x2E80 -> {
                    flushAscii()
                    cjk.append(ch)
                }
                ch.isLetterOrDigit() -> {
                    flushCjk()
                    ascii.append(ch)
                }
                else -> {
                    flushCjk()
                    flushAscii()
                }
            }
        }
        flushCjk()
        flushAscii()
        return tokens
    }

    /** 两个词集的重叠度：0..1，按几何平均归一化，长文本不会因为词多就占便宜 */
    fun overlap(
        cue: Set<String>,
        document: Set<String>,
    ): Double {
        if (cue.isEmpty() || document.isEmpty()) return 0.0
        val hit = cue.count { it in document }
        return hit / kotlin.math.sqrt((cue.size * document.size).toDouble())
    }
}
