package com.dhhxfggg.pjm.ui.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * PJM 统一按钮层级（五级）。
 *
 * 固定五级是为了让每个界面的主次一眼可辨，破坏性操作也足够醒目。
 * **新代码一律用本文件的组件**，不要直接调 Material 的 Button：
 *
 * | 层级 | 组件 | 用在哪 |
 * |---|---|---|
 * | 1 主操作 | [PrimaryActionButton] | 一个界面**只能有一个**（分享 / 导入 / 保存） |
 * | 2 次要 | [TonalActionButton] | 并排的次选动作 |
 * | 3 第三 | [OutlinedActionButton] | 低强调但仍需可见 |
 * | 4 弱化 | [TextActionButton] | 取消 / 跳过 |
 * | 5 危险 | [DangerActionButton] / [DangerConfirmButton] | 删除类；确认按钮用实心红 |
 *
 * 统一样式：胶囊圆角、图标与文字间距 7dp、所有按钮都带图标时图标 18dp。
 */
private val BUTTON_SHAPE = RoundedCornerShape(percent = 50)
private val BUTTON_PADDING = PaddingValues(horizontal = 20.dp, vertical = 11.dp)

/**
 * 描边档边框的透明度。
 *
 * 边框的作用是「提示这里有个控件」，不是「画一个圈」。文字本身已经用主色
 * （对比度 4.76:1，远超正文标准），足够让人认出这是可点入口；边框只需要
 * 提供一个淡淡的轮廓。
 *
 * 两种错误都真实发生过：
 * - 太淡（`outlineVariant` 原值）→ 框等于没有，按钮看着像一段文字；
 * - 太重（中性灰 `outline` 1.4dp）→ 一圈深灰箍在淡蓝卡片上，
 *   和整套配色不是同一个色相，显得突兀。
 *
 * 现在的做法是**取主色同色相、只降不透明度**：轮廓与文字同源，
 * 深浅由透明度控制，视觉上自然属于同一套。
 */
private const val OUTLINED_BORDER_ALPHA = 0.34f

/** 主操作（Filled + 主色渐变 + 投影）。一个界面只应出现一个。 */
@Composable
fun PrimaryActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    // Button 的 containerColor 只接受纯色，因此把渐变画在 Box 上、
    // Button 本身用透明容器叠在上面 —— 这样既保留水波纹与无障碍语义，
    // 又能用上主色渐变。
    Box(
        modifier =
            modifier
                .clip(BUTTON_SHAPE)
                // 禁用态必须**看得出来**（#171）：
                // 旧实现 disabledContainerColor = Transparent 让渐变原样保留，
                // 禁用态看起来和可点态一模一样，只有文字略微变淡。
                // 现在禁用时整块渐变换成灰色。
                .background(if (enabled) pjmPrimaryBrush() else SolidColor(Color.Gray.copy(alpha = 0.45f))),
    ) {
        Button(
            onClick = onClick,
            enabled = enabled,
            // 必须与外框同宽：渐变画在 Box 上、随调用方的 `fillMaxWidth()` 铺满整行，
            // 而 Button 默认只按内容宽度居中。两者宽度不一致时，
            // **只有文字那一小块能点** —— 视觉上一整条大按钮，
            // 点右侧却毫无反应（实测在人格页保存按钮上复现：
            // 视觉宽度 890px，可点区域只有左侧 178px）。
            //
            // 用 fillMaxWidth 而不是改 Box：调用方不传 fillMaxWidth 时
            // 外框本身就是内容宽度，这里再撑满不会有任何变化。
            modifier = Modifier.fillMaxWidth(),
            shape = BUTTON_SHAPE,
            contentPadding = BUTTON_PADDING,
            colors =
                ButtonDefaults.buttonColors(
                    containerColor = Color.Transparent,
                    // 前景色用 onPrimary 而不是写死的 White（#172）：
                    // 动态取色下 primary 可能是浅色调，白字压在浅蓝上对比度不足。
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    disabledContainerColor = Color.Transparent,
                    disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
            elevation = null,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (icon != null) {
                    Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(7.dp))
                }
                Text(text, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

/**
 * 次操作（Tonal：淡主色底 + 深主色字）。
 *
 * 也是「需要一个可见的控件外形、但不想画边框」时的正确选择：
 * 淡色底块本身就能把控件与周围文字区分开，不必再套一圈线。
 *
 * @param trailingIcon 文字**后面**的图标（如下拉触发器的箭头）
 */
@Composable
fun TonalActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    trailingIcon: ImageVector? = null,
    enabled: Boolean = true,
) {
    Button(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        shape = BUTTON_SHAPE,
        contentPadding = BUTTON_PADDING,
        colors =
            ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            ),
        elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(7.dp))
            }
            Text(text, fontWeight = FontWeight.SemiBold)
            if (trailingIcon != null) {
                Spacer(Modifier.width(7.dp))
                Icon(trailingIcon, contentDescription = null, modifier = Modifier.size(18.dp))
            }
        }
    }
}

/**
 * 第三级（描边 + 主色字）。
 *
 * @param trailingIcon 文字**后面**的图标（如「展开下拉」的箭头）。
 *   单独一个参数而不是让调用方自己拼内容：拼内容就绕过了统一组件的
 *   内缩/字重/图标尺寸，等于没统一。这个坑在热力图的下拉触发器上真实出现过 ——
 *   那里为了放一个 ChevronDown 而直接用了 Material 的 `OutlinedButton`。
 */
@Composable
fun OutlinedActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    trailingIcon: ImageVector? = null,
    enabled: Boolean = true,
) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        shape = BUTTON_SHAPE,
        contentPadding = BUTTON_PADDING,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = OUTLINED_BORDER_ALPHA)),
        colors =
            ButtonDefaults.outlinedButtonColors(
                contentColor = MaterialTheme.colorScheme.primary,
            ),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(7.dp))
            }
            Text(text, fontWeight = FontWeight.SemiBold)
            if (trailingIcon != null) {
                Spacer(Modifier.width(7.dp))
                Icon(trailingIcon, contentDescription = null, modifier = Modifier.size(18.dp))
            }
        }
    }
}

/** 弱化（纯文字）。取消 / 跳过这类「不做任何事」的出口。 */
@Composable
fun TextActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    TextButton(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        shape = BUTTON_SHAPE,
        colors =
            ButtonDefaults.textButtonColors(
                contentColor = MaterialTheme.colorScheme.primary,
                // 禁用态必须显式给色。只设 contentColor 时，Material 会用自己的
                // 默认 disabled 前景（在深色底下几乎是背景色）—— 实测人格页
                // 「删除这份人格」在只剩一份被禁用时，字和图标糊进背景里，
                // 用户看不出那里还有一个操作，更看不出「为什么不能点」。
                //
                // onSurfaceVariant 在明暗两套方案里都是「可读但明显弱于正文」的
                // 中性色，正好是禁用态该有的视觉权重。
                disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
            ),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(7.dp))
            }
            Text(text, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** 危险操作（淡红底 + 红字）。用于删除入口，**不是**最终确认。 */
@Composable
fun DangerActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    Button(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        shape = BUTTON_SHAPE,
        contentPadding = BUTTON_PADDING,
        colors =
            ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
            ),
        elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(7.dp))
            }
            Text(text, fontWeight = FontWeight.Bold)
        }
    }
}

/**
 * 危险确认（实心红）。只用在**二次确认对话框的确认按钮**上 ——
 * 与 [DangerActionButton]（淡红，删除入口）形成明确的强度递进：
 * 「你点了删除」和「你确认真的要删」必须看起来不一样。
 */
@Composable
fun DangerConfirmButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    Button(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        shape = BUTTON_SHAPE,
        contentPadding = BUTTON_PADDING,
        colors =
            ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.error,
                contentColor = MaterialTheme.colorScheme.onError,
            ),
        elevation = ButtonDefaults.buttonElevation(defaultElevation = 2.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(7.dp))
            }
            Text(text, fontWeight = FontWeight.Bold)
        }
    }
}

/**
 * 主色渐变画刷：**所有「主色底 + [onPrimary] 文字」的表面共用这一个**。
 *
 * ### 为什么起点不能取 primaryContainer
 * 浅色方案里 primaryContainer 是近白色（#D3ECFF），白字压上去只有 1.22:1 ——
 * 主按钮文字落在渐变中点，实测 2.12:1，肉眼「看得见」但远低于 AA 的 4.5:1。
 * 深色方案反向失败：文字用的是深色 onPrimary，压在深色 primaryContainer 上只有 1.48:1。
 *
 * 所以起点从 primary **朝远离 onPrimary 的方向**偏移，让整段渐变都满足对比度。
 * 偏移量 0.18 是实测取的最小值：浅色 6.74:1 → 4.95:1，深色 7.87:1 → 7.03:1，全程 ≥4.5。
 */
@Composable
fun pjmPrimaryBrush(): Brush {
    val scheme = MaterialTheme.colorScheme
    val away = if (scheme.onPrimary.luminance() > 0.5f) Color.Black else Color.White
    val start = lerp(scheme.primary, away, 0.18f)
    return Brush.linearGradient(listOf(start, scheme.primary))
}

/**
 * 工具栏用的图标按钮。
 *
 * 采用纯图标、无底色的形式：顶栏里多个色块并排会与左侧裸返回箭头冲突，
 * 也会抢走内容本身的注意力。
 *
 * 只有 [danger] 会改变图标颜色（删除用错误红），其余统一中性色；
 * 需要压在彩色容器上（如横幅）时用 [tint] 显式指定。
 *
 * @param iconSize 图标视觉尺寸。默认 21dp；横幅的关闭按钮要小一号（16dp）。
 * @param tint 图标颜色。为 null 时按 [danger] 推导；压在 onPrimaryContainer 这类
 *   非中性底上时必须显式给，否则图标与底色对比度不足。
 */
@Composable
fun PjmIconButton(
    icon: ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    danger: Boolean = false,
    /** 图标下方的 10sp 功能小字；为 null 时只显示图标 */
    caption: String? = null,
    iconSize: Dp = 21.dp,
    tint: Color? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val resolvedTint = tint ?: if (danger) scheme.error else scheme.onSurfaceVariant
    val button: @Composable () -> Unit = {
        // 命中区 48dp、图标仍是 [iconSize]：Material 建议的最小触控目标是 48dp，
        // 42dp 的容器在工具条里并排多项时容易点偏。视觉尺寸不变，只有可点范围变大。
        IconButton(
            onClick = onClick,
            enabled = enabled,
            modifier = modifier.size(48.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = resolvedTint,
                modifier = Modifier.size(iconSize),
            )
        }
    }
    // 视觉规格统一交给 PjmButtonCaption（10sp / 单行 / 同色系更淡），避免工具条出现第二种注释字样式
    if (caption == null) {
        button()
    } else {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            button()
            PjmButtonCaption(caption = caption, color = resolvedTint.copy(alpha = 0.75f))
        }
    }
}
