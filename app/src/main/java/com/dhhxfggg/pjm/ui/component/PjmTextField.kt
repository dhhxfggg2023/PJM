@file:Suppress("DEPRECATION")

package com.dhhxfggg.pjm.ui.component

import androidx.compose.foundation.text.KeyboardActions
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
    keyboardActions: KeyboardActions = KeyboardActions.Default,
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
        keyboardActions = keyboardActions,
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
    keyboardActions: KeyboardActions = KeyboardActions.Default,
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
        keyboardActions = keyboardActions,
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
 *
 * ### 容器必须**不透明**
 * 三个 containerColor 若给 `Transparent`（理由是「输入框应该融进卡片」），
 * 那个理由只在卡片本身不透明时成立。实际上：
 * - 卡片是 `surface @ 0.82`，用户还能把自定义壁纸调到几乎全露；
 * - 深色主题的正文是 `#E2ECF6`（近白）。
 * 于是「近白的字 + 浅色壁纸」直接叠在一起 —— 聊天页底部输入框就是这样，
 * 白字压在浅色照片上完全读不出来。改成半透明只会把同一个问题
 * 变成「能读一点」，换一张更亮的壁纸照样失效。
 *
 * 所以容器取**实体** `surface`：文字与背景的对比度由配色方案本身保证，
 * 与用户选了什么壁纸无关。输入框的外形靠边框承担，不靠透出底色。
 *
 * ### 文字颜色必须显式给
 * `OutlinedTextFieldDefaults.colors()` 只覆盖显式传入的那几项，
 * **其余全部回落到 Material3 自己的默认值**（取的是 `colorScheme.onSurface` 等）。
 * 本项目深色配色的 `onSurface` 是 `#E2ECF6`（近白），看起来应该没问题 ——
 * 但真正的坑是 **disabled 态**：Material 默认 `disabledTextColor = onSurface.copy(alpha = 0.38f)`。
 * 压在深蓝底 `#0B1420` 上，`#E2ECF6` 再乘 38% 不透明度后几乎融进背景，
 * 而聊天页在「未配置 AI 服务」时输入框正是 disabled 的 ——
 * 用户会看到一个空得几乎看不见的框，以为界面坏了。
 *
 * 所以这里把文字、placeholder、label、状态色**全部显式指定**，
 * 不依赖 Material 的任何默认推导。深色下每一项都按本项目的色板给足对比度。
 */
@Composable
private fun textFieldColors(scheme: androidx.compose.material3.ColorScheme) =
    OutlinedTextFieldDefaults.colors(
        // 实体 surface：见上面的「容器必须不透明」
        focusedContainerColor = scheme.surface,
        unfocusedContainerColor = scheme.surface,
        disabledContainerColor = scheme.surface,
        // 未聚焦用「控件边界」档（controlOutline，3.14:1）。
        // 不要降到 outlineVariant（1.32:1）：输入框的标签是浮在边框缺口上的，
        // 边框淡到看不见时，框会碎成几段，用户只能靠一块空白猜哪里能打字。
        unfocusedBorderColor = controlOutline,
        // 已聚焦：主色，明确告诉用户「正在这里输入」
        focusedBorderColor = scheme.primary,
        // 禁用的边框也要看得见：用户得能认出「这里有个输入框，只是现在不能用」
        disabledBorderColor = scheme.onSurfaceVariant.copy(alpha = 0.35f),
        // ---- 文字：正文是主角，永远用最高对比度的 onSurface ----
        focusedTextColor = scheme.onSurface,
        unfocusedTextColor = scheme.onSurface,
        // 禁用态不要用 Material 默认的 38% 透明度（压在深底上看不见）。
        // 降到 0.62 仍然明显淡于正文，但读得清「这里写着什么」。
        disabledTextColor = scheme.onSurface.copy(alpha = 0.62f),
        // ---- placeholder：比正文淡一档，但必须读得清 ----
        focusedPlaceholderColor = scheme.onSurfaceVariant,
        unfocusedPlaceholderColor = scheme.onSurfaceVariant,
        disabledPlaceholderColor = scheme.onSurfaceVariant.copy(alpha = 0.62f),
        // ---- label：浮动在边框上，用主色/强调色区分聚焦状态 ----
        focusedLabelColor = scheme.primary,
        unfocusedLabelColor = scheme.onSurfaceVariant,
        disabledLabelColor = scheme.onSurfaceVariant.copy(alpha = 0.62f),
        // ---- 光标与选区 ----
        cursorColor = scheme.primary,
        // 选区颜色：默认值在深色下对比不足，这里用主色半透明保证可见
        selectionColors =
            androidx.compose.foundation.text.selection.TextSelectionColors(
                handleColor = scheme.primary,
                backgroundColor = scheme.primary.copy(alpha = 0.32f),
            ),
        // 辅助说明文字：错误态用错误色，正常态用次要文字色
        focusedSupportingTextColor = scheme.onSurfaceVariant,
        unfocusedSupportingTextColor = scheme.onSurfaceVariant,
        errorSupportingTextColor = scheme.error,
    )
