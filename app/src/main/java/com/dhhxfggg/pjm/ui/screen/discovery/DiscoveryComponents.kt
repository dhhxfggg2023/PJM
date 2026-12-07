package com.dhhxfggg.pjm.ui.screen.discovery

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dhhxfggg.pjm.ui.component.PjmIconButton

/**
 * 发现页的小型纯展示组件：操作图标与模式切换分类标签。
 *
 * 圆形操作图标，用于分享或删除条目。
 */
@Composable
internal fun DiscoveryActionIcon(
    icon: ImageVector,
    label: String,
    tint: Color = Color.White,
    onClick: () -> Unit,
) {
    // 圆形半透明底衬保留在调用方：这是压在封面上的「浮层」外观，
    // 不属于统一图标按钮的职责（组件是纯图标无底色）。
    PjmIconButton(
        icon = icon,
        contentDescription = label,
        onClick = onClick,
        tint = tint,
        modifier = Modifier.background(Color.Black.copy(alpha = 0.3f), CircleShape),
    )
}

/**
 * 发现模式切换的分类标签。
 *
 * 选中项**垫一层主色胶囊**，未选中只留文字 —— 与底栏选中态的
 * 「靠形状而非仅靠颜色」同一套语言，弱视用户也能分辨。
 *
 * 未选中文字用 `onSurfaceVariant` 而不是半透明白：
 * 这一条下面是用户自己的封面图，颜色不可预期，白色在浅色封面上会消失。
 */
@Composable
internal fun DiscoveryModeTab(
    text: String,
    isSelected: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
        color = if (isSelected) scheme.onPrimary else scheme.onSurfaceVariant,
        maxLines = 1,
        modifier =
            Modifier
                .clip(MaterialTheme.shapes.extraLarge)
                .background(if (isSelected) scheme.primary else Color.Transparent)
                .clickable(onClick = onClick)
                .padding(horizontal = 13.dp, vertical = 7.dp),
    )
}
