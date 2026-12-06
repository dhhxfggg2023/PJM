package com.dhhxfggg.pjm.ui.component

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.controlOutline

/**
 * 输入框的唯一入口。
 *
 * ### 为什么收口
 * 收口前项目里 12 处 `OutlinedTextField` 各自决定样式：有的传 `shape`、
 * 有的传 `colors`、有的什么都不传，于是同一个应用里的输入框边框深浅不一。
 * 而 Material 的默认边框用的是 `outline` 色 —— 那是**控件边界**色，
 * 压在本项目的浅蓝卡片上是一圈明显的深灰，比旁边所有按钮都抢眼。
 *
 * ### 边框为什么这么浅
 * 输入框的「可输入」信号由**标签文字 + 空白区域**承担，边框只是辅助轮廓。
 * 旧的默认边框 1dp `outline`（#6C8DA0 压 #F7FBFF 约 3.39:1）视觉上像一道箍，
 * 一屏里出现两个就把页面的重心全拉到边框上。
 *
 * 现在：
 * - 未聚焦：`outlineVariant`（分隔线色，本来就不抢眼）；
 * - 已聚焦：主色 —— 这是**状态提示**，必须比未聚焦明显，
 *   否则用户看不出当前在哪个框里打字。
 *
 * 两者与整体配色同源（都是蓝系），不会出现中性灰夹在蓝色界面里的割裂感。
 *
 * **宽度不可配**：`OutlinedTextField` 的描边粗细是 Material 内部的
 * `UnfocusedBorderThickness` / `FocusedBorderThickness` 常量（读 1.5.0 的
 * `OutlinedTextFieldDefaults` 确认过没有对应参数），所以这里只统一颜色，
 * 不假装能控制粗细。
 *
 * @param singleLine 单行。多行输入（人格设定、规则）传 false 并配 [minLines]
 * @param isError 校验失败：边框转错误色，配合 [supportingText] 说明原因
 */
@Composable
fun PjmTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    placeholder: String? = null,
    supportingText: String? = null,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    enabled: Boolean = true,
    isError: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        isError = isError,
        singleLine = singleLine,
        minLines = minLines,
        maxLines = maxLines,
        shape = AppShapes.field,
        keyboardOptions = keyboardOptions,
        visualTransformation = visualTransformation,
        label = label?.let { { Text(it) } },
        placeholder = placeholder?.let { { Text(it) } },
        supportingText = supportingText?.let { { Text(it) } },
        leadingIcon = leadingIcon,
        trailingIcon = trailingIcon,
        colors = textFieldColors(scheme),
    )
}

/**
 * 需要**预选一段文字**的场景（例如改名对话框选中主文件名）用这个重载。
 *
 * 为什么单开一个：`TextFieldValue` 携带光标与选区，而 `onValueChange` 的
 * 回调参数也必须跟着变成 `TextFieldValue` —— 两个签名无法用默认参数合并，
 * 强行共用会让「选中范围」这个能力丢失。
 */
@Composable
fun PjmTextField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    placeholder: String? = null,
    supportingText: String? = null,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    enabled: Boolean = true,
    isError: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        isError = isError,
        singleLine = singleLine,
        minLines = minLines,
        maxLines = maxLines,
        shape = AppShapes.field,
        keyboardOptions = keyboardOptions,
        visualTransformation = visualTransformation,
        label = label?.let { { Text(it) } },
        placeholder = placeholder?.let { { Text(it) } },
        supportingText = supportingText?.let { { Text(it) } },
        leadingIcon = leadingIcon,
        trailingIcon = trailingIcon,
        colors = textFieldColors(scheme),
    )
}

/**
 * 两套重载共用的配色 —— 一个事实只有一个所有者，
 * 否则两个重载迟早会配色不一致。
 */
@Composable
private fun textFieldColors(scheme: androidx.compose.material3.ColorScheme) =
    OutlinedTextFieldDefaults.colors(
        focusedContainerColor = androidx.compose.ui.graphics.Color.Transparent,
        unfocusedContainerColor = androidx.compose.ui.graphics.Color.Transparent,
        // 未聚焦用「控件边界」档（controlOutline，3.14:1）。
        // 不要降到 outlineVariant（1.32:1）：输入框的标签是浮在边框缺口上的，
        // 边框淡到看不见时，框会碎成几段，用户只能靠一块空白猜哪里能打字。
        unfocusedBorderColor = controlOutline,
        // 已聚焦：主色，明确告诉用户「正在这里输入」
        focusedBorderColor = scheme.primary,
        // 光标也用主色，与聚焦边框同源
        cursorColor = scheme.primary,
    )
