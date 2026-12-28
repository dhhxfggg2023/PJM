@file:Suppress("DEPRECATION")

package com.dhhxfggg.pjm.ui.component

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.IconPack
import com.dhhxfggg.pjm.ui.theme.PjmIconSize
import com.dhhxfggg.pjm.ui.theme.PjmMotion
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.PjmStroke
import com.dhhxfggg.pjm.ui.theme.chatSp

/**
 * 聊天输入卡片：文本框 + 底部动作行，装在**同一张圆角卡**里。
 *
 * ### 为什么不是「输入框 + 框外的按钮」
 * 那样是三个互不相干的控件排成一行：输入框自己带边框、按钮飘在框外、
 * 焦点态在边框上跳。用户看到的是「一个框 + 两个东西」，而聊天输入区应该是
 * **一个整体**：写字的地方、发图的地方、按发送的地方都属于同一个容器。
 *
 * 所以这里：
 *  - 一张实心圆角卡（外形由卡片承担，外面不再画分隔线）；
 *  - 卡内上排是**无边框**文本框（`BasicTextField`，不叠第二层框）；
 *  - 卡内下排是动作行：发图在左、发送在右；
 *  - 焦点态改的是**卡片描边**颜色，不是另一个控件的边框。
 *
 * ### 尺寸的来由
 * 文本 16sp / 24sp 行高（比表单的 14sp 大一档 —— 这里是长段阅读与输入）；
 * 发送圆 32dp、图标 16dp：圆比图标大一圈，按得准又不会把整行撑成一排按钮；
 * 卡片内边距 14/8/8/4，上下不等 —— 文字行自带行高，下排按钮自带 32dp，
 * 上下都取 8 会让文字看起来偏下。
 *
 * ### 为什么用 [BasicTextField]
 * Material 的 `OutlinedTextField` / `TextField` 自带 56dp 最小高度、标签浮动动画、
 * 底部指示线，在 5 行以内的小输入区里全是累赘，内边距也不受控。
 * `BasicTextField` 的高度完全由内容决定，`decorationBox` 只负责画占位符。
 *
 * @param canSend 现在按发送是否有意义（有字或有附件）
 * @param onSendInterrupt 生成中插话：非 null 时在停止键左边多一个立即发送
 * @param onPickAttachment 附件入口；null = 不显示按钮
 */
@Composable
fun PjmChatComposer(
    value: String,
    onValueChange: (String) -> Unit,
    iconPack: IconPack,
    placeholder: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    busy: Boolean = false,
    canSend: Boolean = false,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onPickAttachment: (() -> Unit)? = null,
    /** 附件面板是否展开：展开时把按钮点亮，用户知道再点一次会收起 */
    attachmentSlotActive: Boolean = false,
    onSendInterrupt: (() -> Unit)? = null,
    maxLines: Int = 5,
) {
    val scheme = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    // 描边只在聚焦时转主色，且与底栏胶囊同一套颜色动画 ——
    // 不这样写，聚焦会像「突然亮起一条线」。
    val borderColor by animateColorAsState(
        targetValue = if (focused) scheme.primary.copy(alpha = 0.5f) else scheme.outlineVariant,
        animationSpec = PjmMotion.color(),
        label = "composer-border",
    )
    val bodyStyle =
        TextStyle(
            color = scheme.onSurface,
            fontSize = chatSp(16f),
            lineHeight = chatSp(24f),
        )

    Column(
        modifier =
            modifier
                .fillMaxWidth()
                // 多行输入时高度变化要平滑：直接跳变会让整块输入区「弹一下」，
                // 键盘弹起/收起时尤其明显。
                .animateContentSize(animationSpec = PjmMotion.selection())
                .clip(AppShapes.card)
                .background(scheme.surface)
                .border(PjmStroke.Hairline, borderColor, AppShapes.card)
                .padding(start = PjmSpacing.CardPadding, end = PjmSpacing.Small, top = PjmSpacing.Small, bottom = PjmSpacing.Hair),
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            enabled = enabled,
            textStyle = bodyStyle,
            cursorBrush = SolidColor(scheme.primary),
            maxLines = maxLines,
            interactionSource = interaction,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = MIN_INPUT_HEIGHT, max = MAX_INPUT_HEIGHT)
                    .padding(vertical = PjmSpacing.Hair),
            decorationBox = { inner ->
                Box {
                    if (value.isEmpty()) {
                        Text(
                            text = placeholder,
                            style = bodyStyle.copy(color = scheme.onSurfaceVariant.copy(alpha = 0.7f)),
                        )
                    }
                    inner()
                }
            },
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(PjmSpacing.Hair),
        ) {
            // 附件入口放在卡片内部左下：它属于「这次输入」的一部分。
            // 现在的说法是「加号」而不是「图片」图标 —— 里面能选的不只是图。
            if (onPickAttachment != null) {
                ComposerSlot(
                    description = stringResource(R.string.chat_attachment_title),
                    enabled = enabled,
                    onClick = onPickAttachment,
                ) {
                    Icon(
                        imageVector = iconPack.actionPlus,
                        contentDescription = null,
                        // 面板展开时点亮：与卡片描边同一个主色，告诉用户「再点一次收起」
                        tint = if (attachmentSlotActive) scheme.primary else scheme.onSurfaceVariant,
                        modifier = Modifier.size(PjmIconSize.Inline),
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            // 生成中插话：取消当前生成再把这句话发出去。「停止」靠右（主操作位），
            // 「立即发送」在它左边。
            if (busy && onSendInterrupt != null) {
                ComposerSlot(
                    description = stringResource(R.string.chat_send_interrupt),
                    enabled = true,
                    onClick = onSendInterrupt,
                ) {
                    Icon(
                        imageVector = iconPack.actionSend,
                        contentDescription = null,
                        tint = scheme.primary,
                        modifier = Modifier.size(PjmIconSize.Inline),
                    )
                }
            }
            val actionIcon = if (busy) iconPack.actionStop else iconPack.actionSend
            val actionTint = if (busy || canSend) scheme.onPrimary else scheme.onSurfaceVariant.copy(alpha = 0.45f)
            val actionFill = if (busy || canSend) scheme.primary else Color.Transparent
            CircleAction(
                description = stringResource(if (busy) R.string.chat_stop else R.string.chat_send),
                enabled = busy || canSend,
                onClick = { if (busy) onStop() else onSend() },
                fill = actionFill,
            ) {
                Icon(
                    imageVector = actionIcon,
                    contentDescription = null,
                    tint = actionTint,
                    modifier = Modifier.size(PjmIconSize.Inline),
                )
            }
        }
    }
}

/** 卡片内的小图标槽：36dp 触摸目标，图标本身 18dp */
@Composable
private fun ComposerSlot(
    description: String,
    enabled: Boolean,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    Box(
        modifier =
            Modifier
                .size(SLOT_SIZE)
                .clip(CircleShape)
                .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
                // 点击区是自定义 Box + clickable 而不是 PjmIconButton（图标槽有特定视觉），
                // 所以无障碍语义必须在这里补齐：读屏要能认出这是按钮并读出用途。
                .semantics {
                    this.contentDescription = description
                    role = Role.Button
                },
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

/**
 * 发送/停止圆。
 *
 * 可发送时是**实心主色**圆：它是这张卡里唯一的强操作，要一眼看到。
 * 不可发送时没有底、图标退成次要色 —— 不画一个灰圆，灰圆看着像「禁用但可以按」。
 */
@Composable
private fun CircleAction(
    description: String,
    enabled: Boolean,
    onClick: () -> Unit,
    fill: Color,
    content: @Composable () -> Unit,
) {
    Box(
        modifier =
            Modifier
                .size(TOUCH_SIZE)
                // 触摸区必须裁成圆的：`clickable` 画涟漪时用的是自己的边界，
                // 这里不裁就是一个比方圆更大的**方形**水波 —— 真机反馈
                // 「点发送按钮周围是方形阴影，像粗制滥造」就是它。
                .clip(CircleShape)
                .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
                // 同理：发送/停止圆是自定义 Box + clickable，读屏语义在这里补。
                .semantics {
                    this.contentDescription = description
                    role = Role.Button
                },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier.size(CIRCLE_SIZE).clip(CircleShape).background(fill),
            contentAlignment = Alignment.Center,
        ) {
            content()
        }
    }
}

private val SLOT_SIZE = 36.dp
private val TOUCH_SIZE = 40.dp
private val CIRCLE_SIZE = 32.dp
private val MIN_INPUT_HEIGHT = 24.dp
private val MAX_INPUT_HEIGHT = 132.dp
