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
import androidx.compose.ui.unit.dp
import com.composables.icons.lucide.*
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.util.AudioSettings
import com.dhhxfggg.pjm.ui.component.PjmSlider
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.PresetLavender

// 音频播放设置页。
//
// 均衡器只在系统音频输出支持时才出现：设备不支持时摆一个无效的开关
// 比不摆更糟。所有写入都走同一个设置仓库，页面自己不持有副本。

/**
 * 均衡器面板：5 根纵向推子。
 * 独立成面板而不是并进设置列表：推子要独享手势，拖动时不能被页面滚动抢走。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EqualizerPanel(
    gains: MutableList<Float>,
    onDismiss: () -> Unit,
    onCommit: (Int, Float) -> Unit,
    onReset: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(modifier = Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.eq_title),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                // 一键把 5 段推子归零（0 dB），省去一段段拖回去。
                TextActionButton(text = stringResource(R.string.eq_reset), onClick = onReset)
            }
            // 推子长度跟随可用空间：竖向推子太短就没法微调，因此保底 200dp。
            BoxWithConstraints(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                // 推子只占面板高度的一部分：太高反而不方便拇指够到。
                val travel = (maxHeight * 0.45f).coerceIn(200.dp, 300.dp)
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AudioSettings.BAND_FREQS.indices.forEach { index ->
                        // 每段等分列宽；推子用 fillMaxWidth 撑满本列。
                        // 直接用竖向推子，而不是「横向滑块 + rotate(-90°)」：旋转只改绘制，
                        // 布局尺寸与点击命中区仍留在横向上，窄容器里还得靠 requiredWidth 绕开父约束，
                        // 结果是轨道画得比容器长、手指按下去命中的却是别的位置。直接给竖向推子，三者才能一致。
                        Column(
                            modifier = Modifier.weight(1f),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = (if (gains[index] >= 0f) "+" else "") + gains[index].toInt().toString(),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            PjmSlider(
                                value = gains[index],
                                valueRange = -12f..12f,
                                onValueChange = { gains[index] = it },
                                onValueChangeFinished = { onCommit(index, gains[index]) },
                                vertical = true,
                                // 高度由布局给定，宽度填满本列 —— 这才是真正的纵向推子，
                                // 拖动方向、轨道长度、命中区三者一致。
                                modifier = Modifier.fillMaxWidth().height(travel),
                            )
                            Text(
                                text = AudioSettings.BAND_LABELS[index],
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            Text(
                text = stringResource(R.string.eq_band_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
        }
    }
}

/**
 * 音频播放设置：均衡器与应用内音量。
 * 两者都全局生效，后台播放同样走这套配置。
 */
@Composable
internal fun AudioPlaybackSettings() {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(AudioSettings.isEqualizerEnabled(context)) }
    var volume by remember { mutableFloatStateOf(AudioSettings.appVolume(context)) }
    val gains =
        remember {
            mutableStateListOf<Float>().apply {
                AudioSettings.BAND_FREQS.indices.forEach { add(AudioSettings.bandGainDb(context, it)) }
            }
        }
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
            // 均衡器放在独立面板里用纵向推子：列表里的横向滑块在滚动时很容易被误触，
            // 面板内没有滚动，各推子互不干扰。
            var showEqPanel by remember { mutableStateOf(false) }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text =
                        AudioSettings.BAND_LABELS.indices.joinToString("  ") { index ->
                            AudioSettings.BAND_LABELS[index] + " " + gains[index].toInt().toString()
                        },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextActionButton(text = stringResource(R.string.eq_adjust), onClick = { showEqPanel = true })
            }
            if (showEqPanel) {
                EqualizerPanel(
                    gains = gains,
                    onDismiss = { showEqPanel = false },
                    onCommit = { index, value -> AudioSettings.setBandGainDb(context, index, value) },
                    onReset = {
                        for (index in gains.indices) {
                            gains[index] = 0f
                            AudioSettings.setBandGainDb(context, index, 0f)
                        }
                    },
                )
            }
        }
        SettingsCategory(title = stringResource(R.string.settings_cat_volume)) {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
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
