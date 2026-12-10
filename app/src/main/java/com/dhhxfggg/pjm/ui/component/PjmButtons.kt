package com.dhhxfggg.pjm.ui.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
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
import com.dhhxfggg.pjm.ui.theme.dangerRed
import com.dhhxfggg.pjm.ui.theme.onDangerRed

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
                // 若 disabledContainerColor = Transparent，渐变会原样保留，
                // 禁用态看起来和可点态一模一样，只有文字略微变淡。
                // 所以禁用时整块渐变换成灰色。
                .background(if (enabled) pjmPrimaryBrush() else SolidColor(Color.Gray.copy(alpha = 0.45f))),
    ) {
        Button(
            onClick = onClick,
            enabled = enabled,
            // 必须与外框同宽：渐变画在 Box 上、随调用方的 `fillMaxWidth()` 铺满整行，
            // 而 Button 默认只按内容宽度居中。两者宽度不一致时，
            // **只有文字那一小块能点** —— 视觉上一整条大按钮，
            // 点右侧却毫无反应。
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
                    // 用「配对色槽」而不是写死颜色 —— 换主题时底色与文字一起变，
                    // 不会出现浅底浅字。（动态取色已移除，配色只有 Color.kt 一个来源。）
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
        // 同样补一圈淡主色描边：primaryContainer 与页面底的分离度只有
        // 1.20:1（浅）/ 2.09:1（深），光靠底色几乎看不出按钮边界。
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.30f)),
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

/**
 * 弱化（纯文字）。取消 / 跳过这类「不做任何事」的出口。
 *
 * @param contentColor 前景色；null = 用主题主色。
 *   放在错误卡这类**非主色底**上时必须显式给 ——
 *   主色压在 errorContainer 上对比度不足（浅色主题里主色 #0074BE 压 #FFDAD6
 *   只有约 2.6:1，远低于 AA 的 4.5:1）。
 */
@Composable
fun TextActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    contentColor: androidx.compose.ui.graphics.Color? = null,
) {
    TextButton(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        shape = BUTTON_SHAPE,
        colors =
            ButtonDefaults.textButtonColors(
                contentColor = contentColor ?: MaterialTheme.colorScheme.primary,
                // 禁用态必须显式给色。只设 contentColor 时，Material 会用自己的
                // 默认 disabled 前景（在深色底下几乎是背景色）—— 禁用项的
                // 字和图标会糊进背景里，用户看不出那里还有一个操作，
                // 更看不出「为什么不能点」。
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

/**
 * 危险操作（淡红底 + 红字）。用于删除入口，**不是**最终确认。
 *
 * ### 为什么加一圈描边
 * 淡红底与卡片底太接近了：浅色主题下 `errorContainer`(#FFDAD6) 压在
 * `surface`(#FBFDFF) 上只有 **1.27:1**，深色下 `#93000A` 压 `#0B1420` 只有 **1.98:1**。
 * 也就是说按钮的**外形**几乎不存在，只有那行红字在提示这里能点 ——
 * 一排并排的按钮里分不出哪一块是按钮、边界在哪。
 *
 * 补一圈同色系（错误红）描边：轮廓回来了，且与文字同源，不会像中性灰那样突兀。
 * 底色保持淡红不变（它承担「危险但还没确认」的强度，比实心红弱一档）。
 */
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
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.45f)),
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
 *
 * ### 为什么底色不用 `colorScheme.error`
 * `error` 在 Material3 里是**文字/图标**色槽：深色方案里它是 #FFB4AB（浅珊瑚），
 * 配对的 `onError` 是 #690005（近黑红）。拿它当填充色，深色主题下会渲染成
 * **一块淡粉色按钮配近黑色文字** —— 既不像危险操作，观感也很怪。
 * 实心红 + 白字是控件语义，M3 色槽里没有，用 [dangerRed] / [onDangerRed]。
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
                containerColor = dangerRed,
                contentColor = onDangerRed,
                disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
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
 * 主按钮文字落在渐变中点，只有 2.12:1，肉眼「看得见」但远低于 AA 的 4.5:1。
 * 深色方案反向失败：文字用的是深色 onPrimary，压在深色 primaryContainer 上只有 1.48:1。
 *
 * 所以起点从 primary **朝远离 onPrimary 的方向**偏移，让整段渐变都满足对比度。
 * 偏移量 0.18 是让起点与 primary 两端都保持 ≥4.5:1 的最小取值。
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
 * @param containerSize 可点区域尺寸。默认 48dp（Material 建议的最小触控目标）。
 *   媒体播放器那种大号按钮（64/80dp）必须显式传大值 —— 否则图标会被 48dp
 *   容器夹回去，调用方只能靠外层 `Modifier.size()` 绕开组件自己的尺寸，
 *   等于组件的参数不生效。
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
    iconSize: Dp = 21.dp,
    containerSize: Dp = 48.dp,
    tint: Color? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val resolvedTint = tint ?: if (danger) scheme.error else scheme.onSurfaceVariant
    // 命中区默认 48dp（Material 建议的最小触控目标，42dp 在工具条里并排时容易点偏）；
    // 视觉尺寸由 [iconSize] 独立控制，两者互不干扰。
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.size(containerSize),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = resolvedTint,
            modifier = Modifier.size(iconSize),
        )
    }
}
