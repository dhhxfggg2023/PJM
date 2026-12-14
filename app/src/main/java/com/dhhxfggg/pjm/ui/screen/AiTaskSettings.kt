package com.dhhxfggg.pjm.ui.screen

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
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.rememberIconPack
import com.dhhxfggg.pjm.ui.viewmodel.AiSettingsViewModel

/**
 * 后台任务页：长对话摘要与心情识别。
 *
 * ### 为什么合并成一页
 * 两者回答的是同一个问题：「哪些任务会在后台替我发请求、各用哪个模型」。
 * 旧版它们分散在 AI 首页的长列表里，中间隔着记忆和搜索，用户无法比较它们的代价。
 *
 * ### 为什么默认关、模型分别选
 * 它们都在用户看不见的地方发请求，不能有「装完自己就开始花钱」的默认。
 * 摘要与心情的判断时机也不同：摘要在回答之后，心情在发送之前；
 * 所以模型必须分开选，不能共用一个「后台模型」。
 */
@Composable
internal fun AiTaskSettings(
    viewModel: AiSettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val iconPack = rememberIconPack()
    var showDigestPicker by remember { mutableStateOf(false) }
    var showMoodPicker by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        Text(
            text = stringResource(R.string.ai_page_tasks_intro),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = PjmSpacing.Large, vertical = PjmSpacing.Small),
        )

        // ---- 长对话摘要 ----
        SettingsCategory(title = stringResource(R.string.ai_digest_title)) {
            Text(
                text = stringResource(R.string.ai_digest_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Tight),
            )
            SettingsSwitch(
                icon = iconPack.actionRotate,
                title = stringResource(R.string.ai_digest_enable),
                description =
                    if (state.taskModels.digestEnabled) {
                        stringResource(R.string.ai_digest_enable_desc_on)
                    } else {
                        stringResource(R.string.ai_digest_enable_desc_off)
                    },
                checked = state.taskModels.digestEnabled,
                onCheckedChange = { viewModel.saveTaskModels(state.taskModels.copy(digestEnabled = it)) },
            )
            if (state.taskModels.digestEnabled) {
                val digestProfile = state.profiles.firstOrNull { it.id == state.taskModels.digestProviderId }
                val digestModel = digestProfile?.models?.firstOrNull { it.id == state.taskModels.digestModelId }
                SettingsButton(
                    icon = iconPack.setAi,
                    title = stringResource(R.string.ai_digest_model),
                    description =
                        if (digestProfile != null && digestModel != null) {
                            digestProfile.displayName + " · " + digestModel.label
                        } else {
                            stringResource(R.string.ai_digest_model_unset)
                        },
                    onClick = { showDigestPicker = true },
                )
                if (state.digestCount > 0) {
                    Text(
                        text = stringResource(R.string.ai_digest_count, state.digestCount),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Hair),
                    )
                }
            }
        }

        // ---- 心情识别 ----
        SettingsCategory(title = stringResource(R.string.ai_mood_title)) {
            Text(
                text = stringResource(R.string.ai_mood_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Tight),
            )
            SettingsSwitch(
                icon = iconPack.stateSparkle,
                title = stringResource(R.string.ai_mood_enable),
                description =
                    if (state.taskModels.moodEnabled) {
                        stringResource(R.string.ai_mood_enable_desc_on)
                    } else {
                        stringResource(R.string.ai_mood_enable_desc_off)
                    },
                checked = state.taskModels.moodEnabled,
                onCheckedChange = { viewModel.saveTaskModels(state.taskModels.copy(moodEnabled = it)) },
            )
            if (state.taskModels.moodEnabled) {
                val moodProfile = state.profiles.firstOrNull { it.id == state.taskModels.moodProviderId }
                val moodModel = moodProfile?.models?.firstOrNull { it.id == state.taskModels.moodModelId }
                SettingsButton(
                    icon = iconPack.setAi,
                    title = stringResource(R.string.ai_mood_model),
                    description =
                        if (moodProfile != null && moodModel != null) {
                            moodProfile.displayName + " · " + moodModel.label
                        } else {
                            stringResource(R.string.ai_mood_model_unset)
                        },
                    onClick = { showMoodPicker = true },
                )
                Text(
                    text = stringResource(R.string.ai_mood_privacy),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Tight),
                )
            }
        }

        Spacer(Modifier.height(PjmSpacing.Panel))
        SettingsBottomSpacer()
    }

    if (showDigestPicker) {
        TaskModelPickerDialog(
            title = stringResource(R.string.ai_digest_pick_title),
            description = stringResource(R.string.ai_digest_pick_desc),
            emptyText = stringResource(R.string.ai_digest_pick_empty),
            profiles = state.profiles,
            iconPack = iconPack,
            onPick = { profile, modelId ->
                showDigestPicker = false
                viewModel.saveTaskModels(
                    state.taskModels.copy(
                        digestProviderId = profile.id,
                        digestModelId = modelId,
                    ),
                )
            },
            onDismiss = { showDigestPicker = false },
        )
    }

    if (showMoodPicker) {
        TaskModelPickerDialog(
            title = stringResource(R.string.ai_mood_pick_title),
            description = stringResource(R.string.ai_mood_pick_desc),
            emptyText = stringResource(R.string.ai_mood_pick_empty),
            profiles = state.profiles,
            iconPack = iconPack,
            onPick = { profile, modelId ->
                showMoodPicker = false
                viewModel.saveTaskModels(
                    state.taskModels.copy(
                        moodProviderId = profile.id,
                        moodModelId = modelId,
                    ),
                )
            },
            onDismiss = { showMoodPicker = false },
        )
    }
}
