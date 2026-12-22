package com.dhhxfggg.pjm.domain.audio

import com.dhhxfggg.pjm.R

/**
 * 内建预设 id → 本地化名称资源。
 *
 * 界面与 AI 的音频能力共用这一份映射：新增内建预设时 [when] 必须补分支，否则编译失败。
 */
internal fun builtinPresetLabelRes(id: String): Int =
    when (id) {
        "builtin_flat" -> R.string.eq_preset_flat
        "builtin_pop" -> R.string.eq_preset_pop
        "builtin_rock" -> R.string.eq_preset_rock
        "builtin_jazz" -> R.string.eq_preset_jazz
        "builtin_classical" -> R.string.eq_preset_classical
        "builtin_vocal" -> R.string.eq_preset_vocal
        "builtin_bass" -> R.string.eq_preset_bass
        "builtin_treble" -> R.string.eq_preset_treble
        "builtin_electronic" -> R.string.eq_preset_electronic
        "builtin_night" -> R.string.eq_preset_night
        else -> R.string.eq_preset_flat
    }
