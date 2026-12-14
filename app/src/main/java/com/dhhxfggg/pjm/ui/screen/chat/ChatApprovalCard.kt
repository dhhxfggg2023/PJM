package com.dhhxfggg.pjm.ui.screen.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.ChatService
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.component.TonalActionButton
import com.dhhxfggg.pjm.ui.theme.AppShapes

/**
 * 提议卡：工具执行前问用户一次。
 *
 * ### 这张卡必须说清三件事
 *
 * 1. **要做什么** —— 只写「AI 想修改设置」用户没法判断，
 *    得说「改的是哪一项」。
 * 2. **可不可逆** —— 「删除后无法恢复」与「改错了可以改回来」不是一个量级，
 *    用户要靠这个自己判断要不要批。
 * 3. **有哪些选择** —— 允许一次 / 本会话内都允许 / 拒绝。
 *
 * ### 为什么「本会话内都允许」不是给所有操作
 *
 * 只有只读与联网检索给这个选项。删除、系统操作不可逆；写入、设置、下载
 * 也会改数据，批一次「本会话内都允许」等于把一整个类别的执行权交出去。
 * 是否可用由 [ChatService.ApprovalRequest.canRemember] 决定，不在这里另判一套。
 *
 * @property onApprove 允许这一次
 * @property onApproveForSession 本会话内同类操作不再询问
 * @property onReject 拒绝
 */
@Composable
internal fun ApprovalCard(
    request: ChatService.ApprovalRequest,
    onApprove: () -> Unit,
    onApproveForSession: () -> Unit,
    onReject: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = AppShapes.inner,
        color = scheme.secondaryContainer,
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = stringResource(R.string.chat_approval_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = scheme.onSecondaryContainer,
            )
            Spacer(Modifier.padding(top = 6.dp))
            Text(
                text = request.description,
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSecondaryContainer,
            )
            Spacer(Modifier.padding(top = 4.dp))
            Text(
                text = request.impact,
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSecondaryContainer.copy(alpha = 0.8f),
            )
            Spacer(Modifier.padding(top = 12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TonalActionButton(
                    text = stringResource(R.string.chat_approval_allow),
                    onClick = onApprove,
                )
                if (request.canRemember) {
                    Spacer(Modifier.width(4.dp))
                    TextActionButton(
                        text = stringResource(R.string.chat_approval_allow_session),
                        onClick = onApproveForSession,
                    )
                }
                Spacer(Modifier.width(4.dp))
                TextActionButton(
                    text = stringResource(R.string.chat_approval_reject),
                    onClick = onReject,
                )
            }
        }
    }
}
