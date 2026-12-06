package com.dhhxfggg.pjm.ui.component

import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 分隔线的唯一入口。
 *
 * ### 为什么要收口
 * 收口前项目里有 9 处 `HorizontalDivider`，各自决定粗细与透明度：
 * `0.5dp` / 默认 `1dp`、`outlineVariant` 原样 / `alpha 0.8` / `0.45` / `0.4`……
 * 每处单看都有理由（「代码块里要更淡」「文件列表里要更细」），
 * 放在一起就成了**同一类东西有五种外观**。
 *
 * 分隔线是「结构信号」，不是装饰：它的强度应当由**层级**决定，
 * 而不是每个调用点临时挑一个 alpha。所以这里只留两档。
 *
 * ### 为什么默认用 `outlineVariant` 而不是 `outline`
 * `outlineVariant` 是**分隔线**色（低对比，恰当地不抢眼）；
 * `outline` 是**控件边界**色（≥3:1，用于按钮/输入框）。
 * 两者语义不同，见 `PjmSpacing.kt` 里 `iconTintOnBlock` 附近的说明。
 * 分隔线若用 `outline` 会变成一条条抢眼的横线，反而破坏层次。
 *
 * @param strength 分隔强度。见 [PjmDividerStrength]。
 */
@Composable
fun PjmDivider(
    modifier: Modifier = Modifier,
    strength: PjmDividerStrength = PjmDividerStrength.Normal,
) {
    val scheme = MaterialTheme.colorScheme
    HorizontalDivider(
        modifier = modifier,
        thickness = strength.thickness,
        color = scheme.outlineVariant.copy(alpha = strength.alpha),
    )
}

/**
 * 分隔强度只有两档，对应两种真实的结构层级。
 *
 * 不做成任意 alpha 参数：那样调用方又会各自挑数字，回到收口前的状态。
 */
enum class PjmDividerStrength(
    val thickness: Dp,
    val alpha: Float,
) {
    /** 内容块之间（列表分组、对话框区块）—— 看得见，但不抢内容 */
    Normal(0.5.dp, 0.8f),

    /** 密集内容内部（Markdown 块、工具回执）—— 只提供极轻的结构提示 */
    Subtle(0.5.dp, 0.45f),
}
