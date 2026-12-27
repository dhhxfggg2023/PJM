package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.ChatContextBudget
import com.dhhxfggg.pjm.domain.ai.ChatContextBudgetStore
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.rememberIconPack

/**
 * 聊天上下文经济性预算设置页（O6）。
 *
 * 三档只影响「每轮请求最多带回多少历史」，与当前提问、system 提示词和最终硬上限无关；
 * 用户按流量与费用自行取舍，默认「标准 32K」与既有行为保持一致。
 */
@Composable
internal fun AiContextBudgetSettings(
    store: ChatContextBudgetStore,
) {
    val mode by store.mode.collectAsStateWithLifecycle(initialValue = ChatContextBudget.Mode.STANDARD)
    val iconPack = rememberIconPack()
    var showPicker by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        SettingsCategory(title = stringResource(R.string.ai_context_budget_title)) {
            Text(
                text = stringResource(R.string.ai_context_budget_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Tight),
            )
            SettingsButton(
                icon = iconPack.setAi,
                title = stringResource(R.string.ai_hub_context_budget),
                description = stringResource(R.string.ai_hub_context_budget_desc, stringResource(modeLabel(mode))),
                onClick = { showPicker = true },
            )
        }
        Spacer(Modifier.height(PjmSpacing.Panel))
        SettingsBottomSpacer()
    }

    if (showPicker) {
        PjmAeroDialog(
            onDismissRequest = { showPicker = false },
            title = stringResource(R.string.ai_context_budget_title),
            confirmButton = {
                TextActionButton(
                    text = stringResource(R.string.ai_cancel),
                    onClick = { showPicker = false },
                )
            },
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(PjmSpacing.Hair),
            ) {
                ChatContextBudget.Mode.entries.forEach { candidate ->
                    SettingsButton(
                        icon = iconPack.setAi,
                        title = stringResource(modeLabel(candidate)),
                        accent = if (candidate == mode) MaterialTheme.colorScheme.primary else null,
                        onClick = {
                            showPicker = false
                            if (candidate != mode) store.saveMode(candidate)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun modeLabel(mode: ChatContextBudget.Mode): Int =
    when (mode) {
        ChatContextBudget.Mode.ECONOMY -> R.string.ai_context_budget_economy
        ChatContextBudget.Mode.STANDARD -> R.string.ai_context_budget_standard
        ChatContextBudget.Mode.FOLLOW_WINDOW -> R.string.ai_context_budget_follow_window
    }

/** 供 AI 设置总入口显示当前档位摘要 */
fun ChatContextBudget.Mode.labelRes(): Int =
    when (this) {
        ChatContextBudget.Mode.ECONOMY -> R.string.ai_context_budget_economy
        ChatContextBudget.Mode.STANDARD -> R.string.ai_context_budget_standard
        ChatContextBudget.Mode.FOLLOW_WINDOW -> R.string.ai_context_budget_follow_window
    }
