package com.dhhxfggg.pjm.ui.screen.aiproviders

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.AiProviderProfile
import com.dhhxfggg.pjm.ui.component.PjmCircularProgress
import com.dhhxfggg.pjm.ui.component.PjmDivider
import com.dhhxfggg.pjm.ui.component.PjmSwitch
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.screen.SettingsCategory
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.PjmIconSize
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.rememberIconPack

/** 4. 操作：设为当前 / 启用停用 / 自检 / 删除 */
@Composable
internal fun ActionsSection(
    profile: AiProviderProfile,
    isActive: Boolean,
    isTesting: Boolean,
    onSetActive: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onTest: () -> Unit,
    onDelete: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val iconPack = rememberIconPack()
    SettingsCategory(title = stringResource(R.string.ai_providers_section_actions)) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Micro)) {
            // 「设为当前」：已经是当前时不给入口 —— 点了什么都不会变的按钮
            // 比没有按钮更让人困惑。
            if (!isActive) {
                PrimaryActionButton(
                    text = stringResource(R.string.ai_providers_switch_confirm),
                    icon = iconPack.actionCheck,
                    onClick = onSetActive,
                    enabled = profile.enabled && profile.isComplete,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(PjmSpacing.Small))
            }
            ActionRow(
                icon = iconPack.actionTestTube,
                title = stringResource(R.string.ai_providers_test),
                onClick = onTest,
                enabled = !isTesting && profile.isComplete,
                trailing = isTesting,
            )
            ActionRow(
                icon = iconPack.setAi,
                title = stringResource(R.string.ai_providers_enable),
                onClick = { onToggleEnabled(!profile.enabled) },
                trailingSwitch = profile.enabled,
                onSwitchChange = onToggleEnabled,
            )
            PjmDivider(modifier = Modifier.padding(vertical = PjmSpacing.Tight))
            ActionRow(
                icon = iconPack.actionDelete,
                title = stringResource(R.string.ai_providers_delete),
                onClick = onDelete,
                danger = true,
            )
        }
    }
}

/**
 * 详情页里的一个操作行。
 *
 * 统一成「图标 + 标题 + 右侧状态」，让四个操作**看起来是同一类东西**。
 * 用整行可点而不是四个不同颜色的按钮：这一区里「删除」和「自检」
 * 视觉权重应当接近，用按钮样式会让人以为删除也是常规操作。
 */
@Composable
private fun ActionRow(
    icon: ImageVector,
    title: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    danger: Boolean = false,
    trailing: Boolean = false,
    trailingSwitch: Boolean? = null,
    onSwitchChange: ((Boolean) -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val tint = if (danger) scheme.error else scheme.onSurfaceVariant
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(AppShapes.item)
                .clickable(enabled = enabled && trailingSwitch == null, onClick = onClick)
                .padding(vertical = PjmSpacing.Normal, horizontal = PjmSpacing.Hair),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (enabled) tint else tint.copy(alpha = 0.4f),
            modifier = Modifier.size(PjmIconSize.Row),
        )
        Spacer(Modifier.width(13.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            color =
                when {
                    !enabled -> scheme.onSurface.copy(alpha = 0.4f)
                    danger -> scheme.error
                    else -> scheme.onSurface
                },
            modifier = Modifier.weight(1f),
        )
        when {
            trailingSwitch != null ->
                // 这是 SettingsButton 行尾的内嵌开关，不是独立设置行 ——
                // `SettingsSwitch` 是一整行（自带图标+标题+描述），套进来会变成
                // 「行中行」。但配色必须与 SettingsSwitch 用同一套，
                // 否则同一个应用里两种开关长相不同。
                PjmSwitch(
                    checked = trailingSwitch,
                    onCheckedChange = onSwitchChange,
                    enabled = enabled,
                )
            trailing -> PjmCircularProgress(size = 16.dp, strokeWidth = 1.8.dp)
            else ->
                Icon(
                    imageVector = rememberIconPack().actionChevron,
                    contentDescription = null,
                    tint = scheme.onSurfaceVariant.copy(alpha = 0.35f),
                    modifier = Modifier.size(16.dp),
                )
        }
    }
}
