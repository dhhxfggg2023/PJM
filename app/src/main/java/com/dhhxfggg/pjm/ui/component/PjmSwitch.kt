package com.dhhxfggg.pjm.ui.component

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.dhhxfggg.pjm.ui.theme.controlOutline

/**
 * 开关的唯一配色实现。
 *
 * ### 为什么单独抽出这一层
 * 项目里两种开关并存且必须长得一样：
 * - 独立设置行（`SettingsSwitch`：图标 + 标题 + 描述 + 右侧开关）
 * - 列表行尾的内嵌开关（`SettingsButton` 的 `trailingSwitch`，只有开关本身）
 *
 * 后者套不进前者（会变成「行中行」），于是两处各写一遍 `SwitchDefaults.colors`
 * ——这正是「同一类控件两套外观」的老问题：改一处漏另一处。
 * 配色收到这里，两个调用方共用，改一处就是改全部。
 *
 * ### 配色为什么全部显式指定
 * Material 默认在「关」态用 `surfaceVariant` / `outline`，而这个应用的卡片本身是
 * 半透明 surface，两者叠起来后「关」态是一团**比周围更重的深灰**，
 * 与相邻「开」态不像同一套控件。所以：
 * - 开 = 主色轨道 + onPrimary 滑块
 * - 关 = 淡轨道 + 半透明滑块 + `controlOutline` 边框
 *
 * 边框**不能**降到 `outlineVariant`（1.32:1）：开关没有文字标签承担「这里有个控件」
 * 的信号，边框是它在关闭态唯一的外形，必须达 WCAG 1.4.11 的 3:1。
 *
 * @param onCheckedChange 传 null 表示由外层行接管点击（列表行的常见做法）
 */
@Composable
fun PjmSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val scheme = MaterialTheme.colorScheme
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        enabled = enabled,
        colors =
            SwitchDefaults.colors(
                checkedThumbColor = scheme.onPrimary,
                checkedTrackColor = scheme.primary,
                checkedBorderColor = scheme.primary,
                uncheckedThumbColor = scheme.onSurfaceVariant.copy(alpha = 0.75f),
                uncheckedTrackColor = scheme.surfaceVariant.copy(alpha = 0.45f),
                uncheckedBorderColor = controlOutline,
            ),
    )
}
