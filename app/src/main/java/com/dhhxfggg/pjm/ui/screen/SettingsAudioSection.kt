package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.composables.icons.lucide.*
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.util.AudioSettings
import com.dhhxfggg.pjm.ui.component.PjmSlider
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.PresetLavender
import kotlin.math.roundToInt

// 音频播放设置页与它的均衡器页。
//
// 均衡器只在系统音频输出支持时才出现：设备不支持时摆一个无效的开关
// 比不摆更糟。所有写入都走同一个设置仓库，页面自己不持有副本。

/**
 * 均衡器：5 个频段各一行 —— 频率 · 横向推子 · 当前增益。
 *
 * ### 为什么不再用 5 根纵向推子
 * 那版看起来像调音台，实际是三处都难按：
 *  1. 纵向推子只分到屏宽的 1/5，轨道又细又长，49 dp 宽里只有中间 40 dp 能被点到；
 *  2. 它原来是嵌在可滚动设置页里的，竖向拖动同时被页面滚动抢走，
 *     推到一半就变成「页面在滚、推子没动」；
 *  3. 长度还跟滚动容器里的无限高度约束算，实际被夹到 420 dp —— 一屏塞不下，
 *     下面两个频段要滚动才看得见。
 *
 * 改成横向一行一根之后：整行 60 dp 高都能按，拖动方向与页面滚动垂直，
 * 五个频段在一屏内同时可见。
 */
@Composable
internal fun EqualizerPage(
    gains: MutableList<Float>,
    onCommit: (Int, Float) -> Unit,
    onReset: () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
    ) {
        SettingsCategory(title = stringResource(R.string.eq_bands_title)) {
            AudioSettings.BAND_FREQS.indices.forEach { index ->
                BandSlider(
                    label = AudioSettings.BAND_LABELS[index],
                    value = gains[index],
                    onValueChange = { gains[index] = it },
                    onCommit = { onCommit(index, gains[index]) },
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.Normal),
            horizontalArrangement = Arrangement.End,
        ) {
            TextActionButton(text = stringResource(R.string.eq_reset), onClick = onReset)
        }
        Text(
            text = stringResource(R.string.eq_band_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = PjmSpacing.Large, vertical = PjmSpacing.Hair),
        )
        SettingsBottomSpacer()
    }
}

/**
 * 一个频段：名字在左、推子占满中间、增益读数在右。
 *
 * 读数与圆点必须说同一件事，所以数值走 `roundToInt()` 而不是 `toInt()`：
 * 截断会让圆点停在中间偏右、读数却写着 0。
 */
@Composable
private fun BandSlider(
    label: String,
    value: Float,
    onValueChange: (Float) -> Unit,
    onCommit: () -> Unit,
) {
    val db = value.roundToInt()
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Hair),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(52.dp),
        )
        PjmSlider(
            value = value,
            valueRange = -12f..12f,
            onValueChange = onValueChange,
            onValueChangeFinished = onCommit,
            modifier = Modifier.weight(1f).padding(horizontal = PjmSpacing.Small),
        )
        Text(
            text = if (db > 0) "+$db" else db.toString(),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.End,
            modifier = Modifier.width(34.dp),
        )
    }
}

/**
 * 音频播放设置：均衡器与应用内音量。
 * 两者都全局生效，后台播放同样走这套配置。
 *
 * @param gains 五段增益，由设置页持有 —— 摘要行与均衡器页读的必须是同一份，
 *              否则调完返回时摘要还显示旧值
 * @param onOpenEqualizer 打开均衡器页（三级页面，返回回到本页）
 */
@Composable
internal fun AudioPlaybackSettings(
    gains: List<Float>,
    onOpenEqualizer: () -> Unit,
) {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(AudioSettings.isEqualizerEnabled(context)) }
    var volume by remember { mutableFloatStateOf(AudioSettings.appVolume(context)) }
    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        SettingsCategory(title = stringResource(R.string.settings_cat_audio)) {
            SettingsSwitch(
                icon = Lucide.SlidersHorizontal,
                title = stringResource(R.string.audio_eq_enabled),
                description = stringResource(R.string.audio_eq_hint),
                checked = enabled,
                onCheckedChange = {
                    enabled = it
                    AudioSettings.setEqualizerEnabled(context, it)
                },
                accent = PresetLavender,
            )
            // 摘要：五个频段的当前增益。点「调整」进均衡器页 ——
            // 推子不再摊在设置列表里，列表滚动手势和推子拖动互不打架。
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Micro),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text =
                        AudioSettings.BAND_LABELS.indices.joinToString("  ") { index ->
                            val db = gains.getOrNull(index)?.roundToInt() ?: 0
                            AudioSettings.BAND_LABELS[index] + " " + if (db > 0) "+$db" else db.toString()
                        },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextActionButton(text = stringResource(R.string.eq_adjust), onClick = onOpenEqualizer)
            }
        }
        SettingsCategory(title = stringResource(R.string.settings_cat_volume)) {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Hair)) {
                Text(
                    text = stringResource(R.string.audio_app_volume) + "  " + (volume * 100).toInt() + "%",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                PjmSlider(
                    value = volume,
                    valueRange = 0f..1f,
                    onValueChange = { volume = it },
                    onValueChangeFinished = { AudioSettings.setAppVolume(context, volume) },
                )
            }
        }
        SettingsBottomSpacer()
    }
}
