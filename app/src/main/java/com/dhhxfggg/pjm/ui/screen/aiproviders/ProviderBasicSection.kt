package com.dhhxfggg.pjm.ui.screen.aiproviders

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.AiProviderProfile
import com.dhhxfggg.pjm.ui.component.PjmIconButton
import com.dhhxfggg.pjm.ui.component.PjmTextField
import com.dhhxfggg.pjm.ui.screen.SettingsCategory
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.rememberIconPack

/** 1. 基本信息：名字 + 地址 */
@Composable
internal fun BasicSection(
    profile: AiProviderProfile,
    onRename: (String) -> Unit,
    onChangeBaseUrl: (String) -> Unit,
) {
    val iconPack = rememberIconPack()
    SettingsCategory(title = stringResource(R.string.ai_providers_section_basic)) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Micro)) {
            // 名字与地址都用**本地状态 + 手动提交**：
            // 每敲一个字符就写一次 DataStore，输入法联想时会把光标顶掉。
            var name by remember(profile.id, profile.name) { mutableStateOf(profile.name) }
            var baseUrl by remember(profile.id, profile.baseUrl) { mutableStateOf(profile.baseUrl) }
            PjmTextField(
                value = name,
                onValueChange = { name = it },
                modifier = Modifier.fillMaxWidth(),
                label = stringResource(R.string.ai_providers_label_name),
                singleLine = true,
                trailingIcon = {
                    if (name != profile.name) {
                        PjmIconButton(
                            icon = iconPack.actionCheck,
                            contentDescription = stringResource(R.string.action_save),
                            onClick = { onRename(name.trim()) },
                        )
                    }
                },
            )
            Spacer(Modifier.height(PjmSpacing.Compact))
            // 插件档案由插件自己决定端点（manifest 白名单内），没有可编辑的服务地址。
            if (!profile.isPluginProfile) {
                PjmTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = stringResource(R.string.ai_label_base_url),
                    supportingText = stringResource(R.string.ai_desc_base_url),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    trailingIcon = {
                        if (baseUrl.trim() != profile.baseUrl) {
                            PjmIconButton(
                                icon = iconPack.actionCheck,
                                contentDescription = stringResource(R.string.action_save),
                                onClick = { onChangeBaseUrl(baseUrl) },
                            )
                        }
                    },
                )
            }
        }
    }
}
