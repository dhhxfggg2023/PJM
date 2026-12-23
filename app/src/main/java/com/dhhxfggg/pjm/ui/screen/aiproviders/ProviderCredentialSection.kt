package com.dhhxfggg.pjm.ui.screen.aiproviders

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.AiBalanceQuery
import com.dhhxfggg.pjm.domain.ai.AiProviderPresets
import com.dhhxfggg.pjm.domain.ai.AiProviderProfile
import com.dhhxfggg.pjm.ui.component.PjmCircularProgress
import com.dhhxfggg.pjm.ui.screen.SettingsCategory
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.PjmIconSize
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.PjmStroke
import com.dhhxfggg.pjm.ui.theme.rememberIconPack

/** 3. 凭据：API Key（从 ProviderDetailSections 拆出，保持大文件只缩不增）。 */
@Composable
internal fun CredentialSection(
    profile: AiProviderProfile,
    hasKey: Boolean,
    onEditKey: () -> Unit,
    balance: AiBalanceQuery.Balance?,
    balanceLoading: Boolean,
    supportsBalance: Boolean,
    onRefreshBalance: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val iconPack = rememberIconPack()
    val needsKey = AiProviderPresets.byId(profile.presetId)?.requiresApiKey ?: true
    SettingsCategory(title = stringResource(R.string.ai_providers_section_key)) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clip(AppShapes.item)
                    .clickable(onClick = onEditKey)
                    .padding(horizontal = PjmSpacing.Normal, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = iconPack.setKey,
                contentDescription = null,
                tint = scheme.onSurfaceVariant,
                modifier = Modifier.size(PjmIconSize.Row),
            )
            Spacer(Modifier.width(PjmSpacing.Normal))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.ai_label_api_key),
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurface,
                )
                Text(
                    text =
                        when {
                            hasKey -> stringResource(R.string.ai_providers_key_set)
                            needsKey -> stringResource(R.string.ai_providers_key_unset)
                            else -> stringResource(R.string.ai_providers_no_key_needed)
                        },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (needsKey && !hasKey) scheme.error else scheme.onSurfaceVariant,
                )
            }
            // 整行已经是 clickable(onClick = onEditKey)，这里再放一个绑同一动作的按钮
            // 会产生两个无障碍节点做同一件事：读屏把「更换 API Key」播报两遍，
            // 行高还被按钮的内缩撑大。用箭头表示「这行能进去」就够了。
            Icon(
                imageVector = iconPack.actionChevron,
                contentDescription = null,
                tint = scheme.onSurfaceVariant.copy(alpha = 0.35f),
                modifier = Modifier.size(18.dp),
            )
        }
        // 余额：只有服务端真的提供这个接口时才显示（见 AiBalanceQuery）。
        // 不假装支持 —— 查不到的余额不显示，比显示一个猜的数字好。
        if (supportsBalance) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clip(AppShapes.item)
                        .clickable(enabled = hasKey && !balanceLoading, onClick = onRefreshBalance)
                        .padding(horizontal = PjmSpacing.Normal, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = iconPack.setStorage,
                    contentDescription = null,
                    tint = scheme.onSurfaceVariant,
                    modifier = Modifier.size(PjmIconSize.Row),
                )
                Spacer(Modifier.width(PjmSpacing.Normal))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.ai_label_balance),
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurface,
                    )
                    Text(
                        text =
                            when {
                                balanceLoading -> stringResource(R.string.ai_balance_loading)
                                balance != null -> balanceSummary(balance)
                                !hasKey -> stringResource(R.string.ai_balance_need_key)
                                else -> stringResource(R.string.ai_balance_tap)
                            },
                        style = MaterialTheme.typography.labelSmall,
                        color =
                            if (balance != null && !balance.available) {
                                scheme.error
                            } else {
                                scheme.onSurfaceVariant
                            },
                    )
                }
                if (balanceLoading) {
                    PjmCircularProgress(size = 16.dp, strokeWidth = PjmStroke.Emphasis)
                }
            }
        }
    }
}
