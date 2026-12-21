package com.dhhxfggg.pjm.domain.audio

/**
 * 一条均衡器预设：10 段增益（dB）。
 *
 * @param id 稳定标识。内建预设用 `builtin_` 前缀；自订预设用 `custom_` 前缀。
 * @param name 自订预设的用户命名；内建预设留空，由界面按 [id] 取本地化名称。
 * @param gainsDb 长度固定为 [EqualizerSpec.BAND_COUNT]，越界值在构造时夹到合法范围。
 */
data class AudioPreset(
    val id: String,
    val name: String,
    val gainsDb: List<Double>,
    val builtin: Boolean = false,
) {
    /** 规整后的增益数组（固定长度，夹在 ±[EqualizerSpec.GAIN_LIMIT_DB]） */
    fun normalizedGains(): DoubleArray = DoubleArray(EqualizerSpec.BAND_COUNT) { i -> EqualizerSpec.clampGain(gainsDb.getOrElse(i) { 0.0 }) }

    /** 是否所有频段都是 0 dB */
    fun isFlat(): Boolean = normalizedGains().all { it == 0.0 }

    companion object {
        const val BUILTIN_PREFIX = "builtin_"
        const val CUSTOM_PREFIX = "custom_"
    }
}

/**
 * 内建预设库。
 *
 * 数值是面向大众听感的温和起点（最大 ±6 dB），不替代个人耳朵判断；
 * 用户可以在此基础上拖动微调，或另存为自订预设。
 */
object AudioPresets {
    val FLAT_ID = "builtin_flat"

    private fun builtin(
        id: String,
        vararg gains: Double,
    ): AudioPreset =
        AudioPreset(
            id = AudioPreset.BUILTIN_PREFIX + id,
            name = "",
            gainsDb = gains.toList(),
            builtin = true,
        )

    val BUILTINS: List<AudioPreset> =
        listOf(
            builtin("flat", 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0),
            builtin("pop", -1.0, 1.0, 3.0, 4.0, 3.0, 0.0, -1.0, -1.0, 1.0, 2.0),
            builtin("rock", 4.0, 3.0, 1.0, -1.0, -2.0, 0.0, 2.0, 3.0, 4.0, 3.0),
            builtin("jazz", 3.0, 2.0, 1.0, 2.0, -1.0, -1.0, 0.0, 1.0, 2.0, 3.0),
            builtin("classical", 3.0, 2.0, 0.0, 0.0, 0.0, 0.0, -1.0, 1.0, 2.0, 3.0),
            builtin("vocal", -3.0, -2.0, 0.0, 2.0, 4.0, 4.0, 3.0, 1.0, 0.0, -1.0),
            builtin("bass", 6.0, 5.0, 3.0, 0.0, -1.0, 0.0, 0.0, 1.0, 2.0, 2.0),
            builtin("treble", 0.0, 0.0, 0.0, 0.0, 0.0, 1.0, 2.0, 4.0, 5.0, 6.0),
            builtin("electronic", 4.0, 3.0, 0.0, -1.0, -1.0, 1.0, 1.0, 2.0, 4.0, 4.0),
            builtin("night", -2.0, -1.0, 0.0, 2.0, 3.0, 3.0, 2.0, 0.0, -1.0, -2.0),
        )

    val FLAT: AudioPreset get() = BUILTINS.first()

    /** 按 id 找预设（含内建）；找不到返回 null。 */
    fun find(
        id: String,
        customs: List<AudioPreset> = emptyList(),
    ): AudioPreset? = BUILTINS.firstOrNull { it.id == id } ?: customs.firstOrNull { it.id == id }

    /** 自订预设名称允许的最大长度（字符） */
    const val NAME_MAX_LENGTH = 24

    /** 名称规范化：去首尾空白、合并内部连续空白；空名返回 null（调用方应提示用户） */
    fun sanitizeName(raw: String): String? {
        val cleaned = raw.trim().replace(Regex("\\s+"), " ")
        if (cleaned.isEmpty()) return null
        return cleaned.take(NAME_MAX_LENGTH)
    }
}
