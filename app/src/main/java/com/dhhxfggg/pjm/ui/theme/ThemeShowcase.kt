package com.dhhxfggg.pjm.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.dhhxfggg.pjm.ui.theme.PjmSpacing

/**
 * 主题展示内容，仅供 @Preview 渲染，不依赖任何业务或 ViewModel。
 * 用于核对浅色 / 深色两套配色在真实组件上的观感。
 *
 * @param dark true 用深色方案，false 用浅色方案
 */
@Composable
private fun ThemeShowcaseContent(dark: Boolean) {
    val scheme = if (dark) DarkColorScheme else LightColorScheme
    var chipSelected by remember { mutableStateOf(true) }

    MaterialTheme(colorScheme = scheme, typography = pjmTypography(scheme.onBackground)) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = scheme.background,
        ) {
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(PjmSpacing.Large),
                verticalArrangement = Arrangement.spacedBy(PjmSpacing.Roomy),
            ) {
                Text("PJM 资源柜", style = MaterialTheme.typography.headlineMedium)
                Text("完整色槽：secondary / tertiary / container / outline 均已显式覆盖", style = MaterialTheme.typography.bodyMedium)

                // 分类色卡
                Row(horizontalArrangement = Arrangement.spacedBy(PjmSpacing.Compact)) {
                    CategoryDot("图库", PresetForest)
                    CategoryDot("视频", PresetAmber)
                    CategoryDot("音频", PresetRose)
                    CategoryDot("B站", PresetBiliPink)
                    CategoryDot("其他", PresetDustyBlue)
                    CategoryDot("加密", MaterialTheme.colorScheme.primary)
                }

                // 三种按钮在同一配色下的对比：filled / tonal / outlined
                Row(horizontalArrangement = Arrangement.spacedBy(PjmSpacing.Compact)) {
                    Button(onClick = {}) { Text("加密") }
                    FilledTonalButton(onClick = {}) { Text("提取") }
                    OutlinedButton(onClick = {}) { Text("删除") }
                }

                // 表单与选择态控件，外带错误色按钮
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = chipSelected, onCheckedChange = { chipSelected = it })
                    Spacer(Modifier.width(PjmSpacing.Compact))
                    FilterChip(
                        selected = chipSelected,
                        onClick = { chipSelected = !chipSelected },
                        label = { Text("收藏") },
                    )
                    Spacer(Modifier.width(PjmSpacing.Compact))
                    TextButton(onClick = {}) { Text("取消", color = MaterialTheme.colorScheme.error) }
                }

                // 卡片：观察 surfaceContainer 层级带来的抬升差异
                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(PjmSpacing.ScreenGutter), verticalArrangement = Arrangement.spacedBy(PjmSpacing.Small)) {
                        Text("图片库", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text("共 18,632 个项目 · 31.34 GB", style = MaterialTheme.typography.bodySmall)
                        LinearProgressIndicator(
                            progress = { 0.68f },
                            modifier = Modifier.fillMaxWidth().height(PjmSpacing.Tight).clip(RoundedCornerShape(3.dp)),
                        )
                    }
                }
            }
        }
    }
}

/**
 * 分类色卡：圆形色点 + 名称，用于比对分类预设色。
 *
 * @param label 分类名
 * @param color 该分类的预设色
 */
@Composable
private fun CategoryDot(
    label: String,
    color: Color,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(color.copy(alpha = 0.85f)),
        )
        Spacer(Modifier.height(PjmSpacing.Hair))
        Text(label, style = MaterialTheme.typography.labelSmall)
    }
}

@Preview(name = "PJM 主题 - 浅色", showBackground = true)
@Composable
private fun ThemeShowcaseLightPreview() = ThemeShowcaseContent(dark = false)

@Preview(name = "PJM 主题 - 深色", showBackground = true, backgroundColor = 0xFF111318)
@Composable
private fun ThemeShowcaseDarkPreview() = ThemeShowcaseContent(dark = true)
