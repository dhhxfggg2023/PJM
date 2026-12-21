package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmTextField
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.PjmSpacing

/**
 * 均衡器预设命名弹窗（保存新预设 / 重命名自订预设共用）。
 *
 * @param title 弹窗标题
 * @param hint 输入框上方的说明
 * @param initialName 初始文本；保存新预设时为空
 * @param onConfirm 返回去掉首尾空白后的名称；调用方负责持久化并关闭弹窗
 * @param onDismiss 取消 / 点击外部 / 返回键
 */
@Composable
internal fun EqualizerPresetNameDialog(
    title: String,
    hint: String,
    initialName: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var value by remember(initialName) { mutableStateOf(initialName) }
    val trimmed = value.trim()
    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = title,
        confirmButton = {
            PrimaryActionButton(
                text = stringResource(R.string.action_save),
                enabled = trimmed.isNotEmpty(),
                onClick = { onConfirm(trimmed) },
            )
        },
        dismissButton = {
            TextActionButton(
                text = stringResource(R.string.action_cancel),
                onClick = onDismiss,
            )
        },
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = hint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(PjmSpacing.Normal))
            PjmTextField(
                value = value,
                onValueChange = { value = it },
                singleLine = true,
                placeholder = stringResource(R.string.eq_preset_name_placeholder),
                supportingText = stringResource(R.string.eq_preset_name_limit),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
