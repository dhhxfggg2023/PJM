package com.dhhxfggg.pjm.ui.component

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dhhxfggg.pjm.R

private val PagerArrowMinTouchSize = 48.dp

/**
 * 翻页箭头（`‹` / `›`）：在「上一项 / 下一项」之间切换。
 *
 * ### 为什么它需要单独一个组件
 * 项目里这个控件出现了 4 次（传输页的两个月份选择器各两个），
 * 原本每处都直接写 `TextButton { Text("‹") }`。
 * 它和五级按钮层级里任何一档都不是一回事：
 * - 不是「主操作 / 次要 / 第三 / 弱化 / 危险」中的任何一个语义；
 * - 也不是纯图标按钮（`PjmIconButton`）—— 那里用的是 `ImageVector`，
 *   这里是排版字符，且字号要跟标题匹配。
 *
 * 硬套五级会破坏布局语义，但又不能放着不管（守卫会把 `TextButton` 拦下来）。
 * 所以给它一个**语义正确**的归属：`IconButton` + 文字箭头，
 * 尺寸与禁用态在**一处**定义，4 个调用点共用。
 *
 * @param forward true = `›`（下一项），false = `‹`（上一项）
 * @param contentDescription 可选的无障碍标签覆盖；默认按方向取「上一项 / 下一项」
 */
@Composable
fun PagerArrowButton(
    forward: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
) {
    val label = contentDescription ?: stringResource(if (forward) R.string.pager_arrow_next else R.string.pager_arrow_previous)
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier =
            Modifier
                .heightIn(min = PagerArrowMinTouchSize)
                .widthIn(min = PagerArrowMinTouchSize)
                .then(modifier)
                .semantics { this.contentDescription = label },
    ) {
        Text(
            text = if (forward) "›" else "‹",
            modifier = Modifier.clearAndSetSemantics {},
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            // 字号固定：箭头要比旁边的标题明显大一点才看得出是控件，
            // 但跟随 UI 缩放会失真，所以用绝对 sp
            fontSize = 20.sp,
            color =
                if (enabled) {
                    MaterialTheme.colorScheme.primary
                } else {
                    // 禁用态必须显式给色：Material 默认的 disabled 前景
                    // 在半透明卡片上会糊进背景，看不出这里还有一个控件。
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
                },
        )
    }
}
