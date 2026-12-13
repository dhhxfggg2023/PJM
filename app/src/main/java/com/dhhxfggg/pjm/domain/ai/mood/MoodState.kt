package com.dhhxfggg.pjm.domain.ai.mood

/**
 * 一次「AI 判断的用户当前语气」。
 *
 * ### 它是什么，不是什么
 * 它是模型根据用户最近几句话做出的**推断**，只用来调整回答的语气与篇幅。
 * 它不是用户确认过的事实，不是心理诊断，也不表示模型自己有任何情绪。
 * 界面上必须带着「AI 判断 / 可能不准」的说明；用户点「清除」就立刻不再注入。
 *
 * @property label 情绪词，例如「疲惫」；最长 [MAX_LABEL_CHARS]
 * @property tone 建议语气，例如「安慰」；模型没给或给了不认识的词时用「中性」
 * @property confidence 0..1；低于 [MIN_CONFIDENCE] 直接不采用
 * @property createdAt 判断时间；超过 [TTL_MS] 自动失效
 */
data class MoodState(
    val label: String,
    val tone: String,
    val confidence: Double,
    val createdAt: Long,
) {
    fun isFresh(now: Long): Boolean {
        val age = now - createdAt
        return age in 0 until TTL_MS
    }

    companion object {
        const val MAX_LABEL_CHARS = 20
        const val MAX_TONE_CHARS = 20

        /** 45 分钟：够覆盖一段连续的对话，又不至于让旧判断一直挂着 */
        const val TTL_MS = 45L * 60 * 1000

        /** 低于这个置信度宁可不标；标错比不标更打扰 */
        const val MIN_CONFIDENCE = 0.55
    }
}

/**
 * 解析心情判断的输出。
 *
 * 用逐行前缀而不是 JSON：弱模型漏一个引号整段就废了，而这里坏一行只丢一行。
 * 任何一项不合格（没有 MOOD、置信度太低、标签里混进标点）都返回 null ——
 * 「判断不出来」是一个合法结果，不该硬凑一个情绪。
 */
object MoodParser {
    fun parse(
        raw: String,
        now: Long,
    ): MoodState? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        if (text.uppercase() == "NONE") return null
        var label: String? = null
        var tone = "中性"
        var confidence = 0.0
        text
            .replace("\r", "")
            .split('\n')
            .forEach { rawLine ->
                val line = rawLine.trim().trim('`')
                if (line.isEmpty()) return@forEach
                val split = line.indexOf(':').takeIf { it > 0 } ?: line.indexOf('：').takeIf { it > 0 }
                if (split == null) return@forEach
                val key = line.substring(0, split).trim().uppercase()
                val value = line.substring(split + 1).trim()
                when (key) {
                    "MOOD" -> label = sanitize(value, MoodState.MAX_LABEL_CHARS)
                    "TONE" -> sanitize(value, MoodState.MAX_TONE_CHARS)?.let { tone = it }
                    "CONFIDENCE" -> confidence = value.trimEnd('%').toDoubleOrNull()?.let { if (it > 1.0) it / 100.0 else it } ?: 0.0
                }
            }
        val mood = label ?: return null
        if (mood.uppercase() == "NONE") return null
        if (confidence < MoodState.MIN_CONFIDENCE) return null
        return MoodState(
            label = mood,
            tone = tone,
            confidence = confidence.coerceIn(0.0, 1.0),
            createdAt = now,
        )
    }

    /**
     * 只收「一个词」：字母、数字、汉字、空格与常见连接号。
     *
     * 不这么做的话，模型输出里的一整句解释会被注入下一轮请求 ——
     * 那是一个由模型生成、却按「系统判断」进入上下文的注入面。
     */
    private fun sanitize(
        value: String,
        maxChars: Int,
    ): String? {
        val clean =
            value
                .trim()
                .trim('"', '“', '”', '\'', '「', '」')
                .trim()
                .take(maxChars)
        if (clean.isEmpty()) return null
        val allowed = clean.all { it.isLetterOrDigit() || it == ' ' || it == '·' || it == '-' || it == '—' }
        return clean.takeIf { allowed }
    }
}
