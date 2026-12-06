package com.dhhxfggg.pjm.ui.component

import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * 复选框的唯一入口。
 *
 * ### 为什么收口
 * 收口前 7 处 `Checkbox` 里混着三种写法：
 * 默认色、`CheckboxDefaults.colors(checkedColor = error)`（危险操作）、
 * 以及裸 `checked=true, onCheckedChange = {}` 的非受控写法。
 * 同一个勾选框在删除对话框里是红的、在文件卡片里是主色的，
 * 而「红色」这个语义没有名字 —— 下次谁再写一个删除流程，
 * 又得自己想一遍该用什么色。
 *
 * ### 两种语气
 * - [CheckboxTone.Default]：主色，用于普通选择
 * - [CheckboxTone.Danger]：错误红，用于「选中即表示要删除」的列表
 *
 * @param onCheckedChange 传 null 表示由外层容器接管点击（列表行的常见做法）；
 *   直接给回调则复选框自身可点。
 */
@Composable
fun PjmCheckbox(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tone: CheckboxTone = CheckboxTone.Default,
) {
    val colors =
        when (tone) {
            CheckboxTone.Default -> CheckboxDefaults.colors()
            CheckboxTone.Danger ->
                CheckboxDefaults.colors(
                    checkedColor = MaterialTheme.colorScheme.error,
                    checkmarkColor = MaterialTheme.colorScheme.onError,
                )
        }
    Checkbox(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        enabled = enabled,
        colors = colors,
    )
}

/** 复选框语气 */
enum class CheckboxTone {
    /** 主色：普通选择 */
    Default,

    /** 错误红：选中即表示要删除 */
    Danger,
}
