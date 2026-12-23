package com.dhhxfggg.pjm.ui.screen.aiproviders

import androidx.annotation.StringRes
import com.dhhxfggg.pjm.R

/**
 * 预设磁贴的显示名资源 id（按 preset.id 映射，与 [com.dhhxfggg.pjm.domain.ai.AiProviderPresets] 一一对应）。
 *
 * 只作用于「添加服务」磁贴文案，不改 [com.dhhxfggg.pjm.domain.ai.AiProviderPreset.name] ——
 * 后者同时是 [com.dhhxfggg.pjm.domain.ai.AiProviderPreset.toProfile] 建档案时的默认档案名，属于数据层默认值。
 */
@StringRes
internal fun presetTileNameRes(presetId: String): Int? =
    when (presetId) {
        "deepseek" -> R.string.ai_preset_name_deepseek
        "zhipu" -> R.string.ai_preset_name_zhipu
        "moonshot" -> R.string.ai_preset_name_moonshot
        "openai" -> R.string.ai_preset_name_openai
        "ollama" -> R.string.ai_preset_name_ollama
        "lmstudio" -> R.string.ai_preset_name_lmstudio
        "custom" -> R.string.ai_preset_name_custom
        else -> null
    }
