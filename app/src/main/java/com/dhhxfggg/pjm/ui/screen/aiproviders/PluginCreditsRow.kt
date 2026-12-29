package com.dhhxfggg.pjm.ui.screen.aiproviders

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.util.UiText
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.component.asString
import com.dhhxfggg.pjm.ui.theme.PjmSpacing

/**
 * 插件积分余额行：拿到点数显示余额，插件不支持则显示原因；两者都带「刷新积分」入口。
 * 从 PluginAccountSection 拆出，避免那个文件继续增大（类大小棘轮）。
 */
@Composable
internal fun PluginCreditsRow(
    credits: Long?,
    creditsError: UiText?,
    onRefresh: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    when {
        credits != null -> {
            Spacer(Modifier.height(PjmSpacing.Hair))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.ai_plugin_credits, credits),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.primary,
                    modifier = Modifier.weight(1f),
                )
                TextActionButton(
                    text = stringResource(R.string.ai_plugin_credits_refresh),
                    onClick = onRefresh,
                )
            }
        }
        creditsError != null -> {
            val errorText = creditsError.asString()
            Spacer(Modifier.height(PjmSpacing.Hair))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.ai_plugin_credits_unavailable, errorText),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextActionButton(
                    text = stringResource(R.string.ai_plugin_credits_refresh),
                    onClick = onRefresh,
                )
            }
        }
    }
}
