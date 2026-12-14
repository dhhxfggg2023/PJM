package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.AiProviderProfile
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.IconPack
import com.dhhxfggg.pjm.ui.theme.PjmSpacing

/**
 * 选一个「后台任务用的模型」。
 *
 * 摘要、记忆整理、心情判断共用这一份：它们都只需要从「档案 · 模型」里挑一个。
 * 各写一遍的话，迟早一处支持停用的档案、另一处忘掉。
 */
@Composable
internal fun TaskModelPickerDialog(
    title: String,
    description: String,
    emptyText: String,
    profiles: List<AiProviderProfile>,
    iconPack: IconPack,
    onPick: (AiProviderProfile, String) -> Unit,
    onDismiss: () -> Unit,
) {
    val choices =
        profiles
            .filter { it.enabled && it.isComplete }
            .flatMap { profile -> profile.models.map { profile to it } }

    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = title,
        confirmButton = {
            TextActionButton(text = stringResource(R.string.ai_cancel), onClick = onDismiss)
        },
    ) {
        Column {
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = PjmSpacing.Small),
            )
            if (choices.isEmpty()) {
                Text(
                    text = emptyText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                LazyColumn(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp),
                ) {
                    items(choices.size) { index ->
                        val (profile, model) = choices[index]
                        SettingsButton(
                            icon = iconPack.setAi,
                            title = model.label,
                            description = profile.displayName + " · " + model.id,
                            onClick = { onPick(profile, model.id) },
                        )
                    }
                }
            }
        }
    }
}
