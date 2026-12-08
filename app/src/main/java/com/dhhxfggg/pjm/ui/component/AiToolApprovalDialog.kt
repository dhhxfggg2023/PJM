package com.dhhxfggg.pjm.ui.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.gate.ToolApprovalRequest

/**
 * AI 想执行一个有副作用的操作，先问用户同不同意。
 *
 * ### 为什么整个应用只有一个宿主
 * 批准可能在**任何页面**发生：用户在聊天页、在资源柜、甚至已经切到别的页签，
 * 后台的助手都可能发起一次写操作。挂在单个页面里就会出现「请求已发出，
 * 但卡片所在的页面不在前台」→ 用户完全看不到 → 超时按拒绝处理。
 * 所以这里和提示条一样挂在最上层的覆盖层，与当前路由无关。
 *
 * ### 卡片上的话不能来自模型
 * [ToolApprovalRequest.summary] 由闸门按**动作类别**生成固定措辞，
 * [ToolApprovalRequest.arguments] 是工具参数原文（供核对具体要改什么）。
 * 模型自述的 description 一律不展示 —— 被注入的模型可以把它写成
 * 「读取缓存」而实际在删文件，那种文本不能出现在决定按钮旁边。
 */
@Composable
fun PjmToolApprovalDialog(
    request: ToolApprovalRequest,
    onResolve: (id: String, allow: Boolean, rememberAlways: Boolean) -> Unit,
) {
    PjmAeroDialog(
        onDismissRequest = {
            // 点外部 / 返回键 = 不批准。不能默认放行 —— 误触关掉弹窗就执行写操作，
            // 等于给了一个「不知道自己同意了」的入口。
            onResolve(request.id, false, false)
        },
        title = stringResource(R.string.ai_approval_title),
        confirmButton = {
            PrimaryActionButton(
                text = stringResource(R.string.ai_approval_allow),
                onClick = { onResolve(request.id, true, false) },
            )
        },
        // 「始终允许」放在主按钮上方、用次级档：它比「这一次」更强，
        // 所以不能被当成默认动作误点，但也不需要藏进设置页。
        extraButton = {
            TonalActionButton(
                text = stringResource(R.string.ai_approval_always),
                onClick = { onResolve(request.id, true, true) },
            )
        },
        dismissButton = {
            TextActionButton(
                text = stringResource(R.string.ai_approval_deny),
                onClick = { onResolve(request.id, false, false) },
            )
        },
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = request.summary,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.ai_approval_action_class, request.actionClassLabel),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (request.arguments.isNotBlank()) {
                Spacer(Modifier.height(14.dp))
                Text(
                    text = stringResource(R.string.ai_approval_arguments),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
                // 参数可能很长（整段文本、路径），限高后滚动，不撑破弹窗
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(max = 160.dp)
                            .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        text = request.arguments,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        // 等宽 + 低对比会让参数看起来像注释，容易被跳过；
                        // 这里用正文色，因为核对参数是这张卡的第二个用途。
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.ai_approval_once_hint),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}
