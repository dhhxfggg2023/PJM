package com.dhhxfggg.pjm.domain.audio

import android.content.Context
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass
import com.dhhxfggg.pjm.domain.capability.AppAction
import com.dhhxfggg.pjm.domain.capability.AppActionDescriptor
import com.dhhxfggg.pjm.domain.capability.AppActionResult
import com.dhhxfggg.pjm.domain.util.AudioSettings
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * AI 可控的均衡器与高级音效：读写都只经过 [AudioSettings] 这个唯一所有者。
 *
 * 挂在应用能力目录里（id = [ID]），AI 通过 `list_app_actions` 发现、
 * `get_app_action` 读状态、`run_app_action` 执行；执行属于 SETTINGS 档，每次都要用户批准。
 * 一次调用只改传入的字段，其余保持不变；任何参数不合法时整批拒绝，不会只改一半。
 */
@Singleton
class AudioEqAction
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) : AppAction {
        override val descriptor: AppActionDescriptor =
            AppActionDescriptor(
                id = ID,
                title = "均衡器与音效",
                description =
                    "读取并调整 PJM 的 10 段均衡器、前级、低音调谐、限幅器、声道平衡与生效范围。" +
                        "先用 get_app_action 读取当前状态，再只传要改的字段调用 run_app_action；不传的字段保持不变。" +
                        "10 个频段从低频到高频为 31.25/62.5/125/250/500/1000/2000/4000/8000/16000 Hz，每段 ±12 dB。" +
                        "enabled 是均衡器总开关：套用预设或修改频段不会自动打开它，需要时同时传 enabled=true。" +
                        "高级音效（bass/limiter/balance）独立于均衡开关，关闭均衡后仍按各自设置生效。" +
                        "用户说想听感更好但没给具体数值时，可从内建预设里挑一个合适的起点，或做小幅调整（单段一般不超过 ±6 dB）。",
                parameters = PARAMETERS,
                readOnly = false,
                actionClass = AiActionClass.SETTINGS,
            )

        override suspend fun read(): JsonElement {
            val state = AudioSettings.state.value
            return buildJsonObject {
                put("enabled", JsonPrimitive(state.enabled))
                put("presetId", JsonPrimitive(state.selectedPresetId))
                put("presetName", JsonPrimitive(presetDisplayName(state)))
                put("preampDb", JsonPrimitive(state.preampDb))
                put("effectivePreampDb", JsonPrimitive(round2(state.effectivePreampDb)))
                put("autoHeadroom", JsonPrimitive(state.autoHeadroom))
                put("gainsDb", buildJsonArray { state.gainsDb.forEach { add(JsonPrimitive(round2(it))) } })
                put(
                    "bands",
                    buildJsonArray {
                        EqualizerSpec.BANDS_HZ.forEachIndexed { index, hz ->
                            add(
                                buildJsonObject {
                                    put("index", JsonPrimitive(index))
                                    put("hz", JsonPrimitive(hz))
                                    put("label", JsonPrimitive(EqualizerSpec.label(index)))
                                    put("gainDb", JsonPrimitive(round2(state.gainsDb.getOrElse(index) { 0.0 })))
                                },
                            )
                        }
                    },
                )
                put("bassBoostDb", JsonPrimitive(round2(state.bassBoostDb)))
                put("bassFreqHz", JsonPrimitive(round2(state.bassFreqHz)))
                put("limiterEnabled", JsonPrimitive(state.limiterEnabled))
                put("limiterThresholdDb", JsonPrimitive(round2(state.limiterThresholdDb)))
                put("limiterReleaseMs", JsonPrimitive(round2(state.limiterReleaseMs)))
                put("balance", JsonPrimitive(round2(state.balance)))
                put("scope", JsonPrimitive(state.scope.name))
                put(
                    "customPresets",
                    buildJsonArray {
                        state.customPresets.forEach { preset ->
                            add(
                                buildJsonObject {
                                    put("id", JsonPrimitive(preset.id))
                                    put("name", JsonPrimitive(preset.name))
                                    put("gainsDb", buildJsonArray { preset.normalizedGains().forEach { gain -> add(JsonPrimitive(round2(gain))) } })
                                },
                            )
                        }
                    },
                )
            }
        }

        override suspend fun execute(args: Map<String, JsonElement>): AppActionResult {
            val ops =
                when (val parsed = AudioEqPatchParser.parse(args, AudioSettings.state.value)) {
                    is AudioEqParseResult.Invalid -> return AppActionResult.Failed(parsed.message)
                    is AudioEqParseResult.Ok -> parsed.ops
                }
            val messages = ops.map(::apply)
            return AppActionResult.Ok(message = "已更新：" + messages.joinToString("；"), state = read())
        }

        private fun presetDisplayName(state: AudioSettings.State): String {
            if (state.selectedPresetId == AudioSettings.DRAFT_PRESET_ID) return context.getString(R.string.eq_preset_custom_draft)
            val preset = AudioPresets.find(state.selectedPresetId, state.customPresets) ?: return context.getString(R.string.eq_preset_custom_draft)
            return displayName(preset)
        }

        private fun displayName(preset: AudioPreset): String = if (preset.builtin) context.getString(builtinPresetLabelRes(preset.id)) else preset.name

        private fun apply(op: AudioEqOp): String =
            when (op) {
                is AudioEqOp.SetEnabled -> {
                    AudioSettings.setEqualizerEnabled(context, op.value)
                    if (op.value) "均衡器已开启" else "均衡器已关闭"
                }
                is AudioEqOp.ApplyPreset -> {
                    AudioSettings.selectPreset(context, op.preset)
                    "已套用预设「${displayName(op.preset)}」"
                }
                is AudioEqOp.SetGains -> {
                    AudioSettings.setGainsDb(context, op.gains)
                    "已写入 10 段曲线（未保存为预设）"
                }
                is AudioEqOp.SetPreamp -> {
                    AudioSettings.setPreampDb(context, op.value)
                    "手动前级 ${signed(op.value)} dB"
                }
                is AudioEqOp.SetAutoHeadroom -> {
                    AudioSettings.setAutoHeadroom(context, op.value)
                    if (op.value) "自动余量已开启" else "自动余量已关闭"
                }
                is AudioEqOp.SetBassGain -> {
                    AudioSettings.setBassBoostDb(context, op.value)
                    "低音增益 ${signed(op.value)} dB"
                }
                is AudioEqOp.SetBassFreq -> {
                    AudioSettings.setBassFrequency(context, op.value)
                    "低音截止频率 ${whole(op.value)} Hz"
                }
                is AudioEqOp.SetLimiterEnabled -> {
                    AudioSettings.setLimiterEnabled(context, op.value)
                    if (op.value) "限幅器已开启" else "限幅器已关闭"
                }
                is AudioEqOp.SetLimiterThreshold -> {
                    AudioSettings.setLimiterThreshold(context, op.value)
                    "限幅阈值 ${signed(op.value)} dBFS"
                }
                is AudioEqOp.SetLimiterRelease -> {
                    AudioSettings.setLimiterRelease(context, op.value)
                    "限幅释放 ${whole(op.value)} ms"
                }
                is AudioEqOp.SetBalance -> {
                    AudioSettings.setBalance(context, op.value)
                    "声道平衡 ${balanceText(op.value)}"
                }
                is AudioEqOp.SetScope -> {
                    AudioSettings.setScope(context, op.value)
                    "生效范围：${if (op.value == AudioEffectScope.ALL_APPS) "所有应用（系统全局）" else "仅 PJM 内播放"}"
                }
                AudioEqOp.ResetEqualizer -> {
                    AudioSettings.resetEqualizer(context)
                    "已恢复均衡器默认（全平）"
                }
                AudioEqOp.ResetTuning -> {
                    AudioSettings.resetTuning(context)
                    "已重置高级音效"
                }
            }

        companion object {
            const val ID = "audio.equalizer"

            private val PARAMETERS =
                """
                {
                  "type": "object",
                  "properties": {
                    "enabled": {"type": "boolean", "description": "均衡器总开关：true 开启，false 关闭（关闭后高级音效仍独立生效）"},
                    "preset": {"type": "string", "description": "套用预设：内建 id（builtin_flat、builtin_pop、builtin_rock、builtin_jazz、builtin_classical、builtin_vocal、builtin_bass、builtin_treble、builtin_electronic、builtin_night）或自订预设的 id/名称。与 gainsDb 互斥"},
                    "gainsDb": {"type": "array", "items": {"type": "number"}, "minItems": 10, "maxItems": 10, "description": "10 段增益（dB，-12..12），从低频到高频依次为 31.25、62.5、125、250、500、1000、2000、4000、8000、16000 Hz。写入后成为未保存的自订曲线。与 preset 互斥"},
                    "preampDb": {"type": "number", "minimum": -12, "maximum": 12, "description": "手动前级（dB），叠加在自动余量之上"},
                    "autoHeadroom": {"type": "boolean", "description": "自动防削波余量：按频段提升自动压低前级，只降不升"},
                    "bassBoostDb": {"type": "number", "minimum": 0, "maximum": 12, "description": "低音调谐增益（dB），0 为关闭低架滤波"},
                    "bassFreqHz": {"type": "number", "minimum": 60, "maximum": 200, "description": "低音调谐截止频率（Hz）"},
                    "limiterEnabled": {"type": "boolean", "description": "限幅器开关：只压超过阈值的瞬态峰值"},
                    "limiterThresholdDb": {"type": "number", "minimum": -24, "maximum": 0, "description": "限幅阈值（dBFS）"},
                    "limiterReleaseMs": {"type": "number", "minimum": 20, "maximum": 500, "description": "限幅释放时间（毫秒）"},
                    "balance": {"type": "number", "minimum": -1, "maximum": 1, "description": "声道平衡：-1 全左、0 居中、1 全右"},
                    "scope": {"type": "string", "enum": ["PJM_ONLY", "ALL_APPS"], "description": "生效范围：PJM_ONLY 仅 PJM 内播放；ALL_APPS 所有应用（系统全局，依赖设备支持，失败自动退回 PJM 内处理）"},
                    "reset": {"type": "string", "enum": ["equalizer", "tuning"], "description": "恢复默认：equalizer 全平并归零手动前级；tuning 低音归零、限幅关闭、平衡居中。不能与其他参数同时使用"}
                  },
                  "additionalProperties": false
                }
                """.trimIndent()
        }
    }

private fun round2(value: Double): Double = (value * 100.0).roundToInt() / 100.0

private fun signed(value: Double): String {
    val rounded = value.roundToInt()
    return if (rounded > 0) "+$rounded" else "$rounded"
}

private fun whole(value: Double): String = value.roundToInt().toString()

private fun balanceText(balance: Double): String {
    val percent = (abs(balance) * 100).roundToInt()
    return when {
        percent == 0 -> "居中"
        balance < 0 -> "左偏 $percent%"
        else -> "右偏 $percent%"
    }
}
