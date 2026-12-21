package com.dhhxfggg.pjm.domain.audio

import org.json.JSONArray
import org.json.JSONObject

/**
 * 均衡器设置包：导出/导入用的可交换 JSON。
 *
 * 只包含「声音形态」：当前 10 段曲线、手动前级、自动余量、自订预设、低音调谐、限幅、
 * 声道平衡与总开关。**不包含**应用内音量（换了设备/耳机后通常不该沿用）。
 *
 * ### 格式
 * ```json
 * {"format":"pjm-audio-eq","version":1,"enabled":true,"gainsDb":[...10...],"preampDb":0,
 *  "autoHeadroom":true,"presets":[{"name":"我的","gainsDb":[...10...]}],
 *  "bass":{"gainDb":0,"freqHz":100},"limiter":{"enabled":false,"thresholdDb":-1,"releaseMs":100},"balance":0}
 * ```
 *
 * 解析时任何字段越界都会被夹到合法范围，缺失字段取中性默认值；只有文件根本不是这个格式
 * （缺 format/version 或数组长度不对）才返回 null。
 */
data class AudioEqExport(
    val enableEq: Boolean = false,
    val gainsDb: List<Double> = List(EqualizerSpec.BAND_COUNT) { 0.0 },
    val preampDb: Double = 0.0,
    val autoHeadroom: Boolean = true,
    val presets: List<NamedCurve> = emptyList(),
    val bassBoostDb: Double = 0.0,
    val bassFreqHz: Double = AudioTuningSpec.BASS_DEFAULT_FREQ_HZ,
    val limiterEnabled: Boolean = false,
    val limiterThresholdDb: Double = AudioTuningSpec.LIMITER_THRESHOLD_DEFAULT_DB,
    val limiterReleaseMs: Double = AudioTuningSpec.LIMITER_RELEASE_DEFAULT_MS,
    val balance: Double = 0.0,
) {
    data class NamedCurve(
        val name: String,
        val gainsDb: List<Double>,
    )

    companion object {
        const val FORMAT = "pjm-audio-eq"
        const val VERSION = 1
        const val MAX_PRESETS = 40
        const val MAX_TEXT_BYTES = 512 * 1024

        /** 把当前状态编码为格式化 JSON 文本（2 空格缩进，便于人读与版本库比较）。 */
        fun encode(payload: AudioEqExport): String {
            val root = JSONObject()
            root.put("format", FORMAT)
            root.put("version", VERSION)
            root.put("enabled", payload.enableEq)
            root.put("gainsDb", JSONArray(payload.gainsDb.map { round(it) }))
            root.put("preampDb", round(payload.preampDb))
            root.put("autoHeadroom", payload.autoHeadroom)
            val presets = JSONArray()
            payload.presets.forEach { preset ->
                presets.put(JSONObject().put("name", preset.name).put("gainsDb", JSONArray(preset.gainsDb.map { round(it) })))
            }
            root.put("presets", presets)
            root.put("bass", JSONObject().put("gainDb", round(payload.bassBoostDb)).put("freqHz", round(payload.bassFreqHz)))
            root.put(
                "limiter",
                JSONObject()
                    .put("enabled", payload.limiterEnabled)
                    .put("thresholdDb", round(payload.limiterThresholdDb))
                    .put("releaseMs", round(payload.limiterReleaseMs)),
            )
            root.put("balance", round(payload.balance))
            return root.toString(2)
        }

        /** 解析导出包；格式不符返回 null，字段越界自动夹到合法范围。 */
        fun decode(raw: String): AudioEqExport? {
            if (raw.isBlank()) return null
            return runCatching {
                val root = JSONObject(raw)
                if (root.optString("format") != FORMAT) return@runCatching null
                val version = root.optInt("version", -1)
                if (version !in 1..VERSION) return@runCatching null
                // 顶层曲线是导入必填项：缺失、不是数组或不是 10 段一律拒绝，绝不用全平覆盖用户当前曲线
                if (!root.has("gainsDb")) return@runCatching null
                val gains = parseCurve(root.optJSONArray("gainsDb")) ?: return@runCatching null
                val presets =
                    buildList {
                        val arr = root.optJSONArray("presets") ?: return@buildList
                        for (i in 0 until minOf(arr.length(), MAX_PRESETS)) {
                            val obj = arr.optJSONObject(i) ?: continue
                            val name = AudioPresets.sanitizeName(obj.optString("name", "")) ?: continue
                            val curve = parseCurve(obj.optJSONArray("gainsDb")) ?: continue
                            add(NamedCurve(name, curve))
                        }
                    }
                val bass = root.optJSONObject("bass") ?: JSONObject()
                val limiter = root.optJSONObject("limiter") ?: JSONObject()
                AudioEqExport(
                    enableEq = root.optBoolean("enabled", false),
                    gainsDb = gains,
                    preampDb = EqualizerSpec.clampPreamp(root.optDouble("preampDb", 0.0)),
                    autoHeadroom = root.optBoolean("autoHeadroom", true),
                    presets = presets,
                    bassBoostDb = AudioTuningSpec.clampBassGain(bass.optDouble("gainDb", 0.0)),
                    bassFreqHz = AudioTuningSpec.clampBassFreq(bass.optDouble("freqHz", AudioTuningSpec.BASS_DEFAULT_FREQ_HZ)),
                    limiterEnabled = limiter.optBoolean("enabled", false),
                    limiterThresholdDb = AudioTuningSpec.clampLimiterThreshold(limiter.optDouble("thresholdDb", AudioTuningSpec.LIMITER_THRESHOLD_DEFAULT_DB)),
                    limiterReleaseMs = AudioTuningSpec.clampLimiterRelease(limiter.optDouble("releaseMs", AudioTuningSpec.LIMITER_RELEASE_DEFAULT_MS)),
                    balance = AudioTuningSpec.clampBalance(root.optDouble("balance", 0.0)),
                )
            }.getOrNull()
        }

        private fun parseCurve(array: JSONArray?): List<Double>? {
            if (array == null || array.length() != EqualizerSpec.BAND_COUNT) return null
            return List(EqualizerSpec.BAND_COUNT) { i -> EqualizerSpec.clampGain(array.optDouble(i, 0.0)) }
        }

        private fun round(value: Double): Double = Math.round(value * 100.0) / 100.0
    }
}
