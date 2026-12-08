package com.dhhxfggg.pjm.ui.component

import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.dhhxfggg.pjm.ui.theme.controlOutline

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
            // 未选中必须显式给色：Material 默认用的是 onSurfaceVariant + 2dp，
            // 对比度 5.28:1（深色 9.70:1）—— 比页面里任何按钮、任何输入框都重，
            // 一排批量选择框就是一排黑框，这正是「不该有黑色边框」最典型的来源。
            // 改走控件边界档（3.14:1 / 深色 4.19:1）：仍能看出是个方框，但不再压过内容。
            CheckboxTone.Default ->
                CheckboxDefaults.colors(
                    uncheckedColor = controlOutline,
                )
            CheckboxTone.Danger ->
                CheckboxDefaults.colors(
                    uncheckedColor = controlOutline,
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
