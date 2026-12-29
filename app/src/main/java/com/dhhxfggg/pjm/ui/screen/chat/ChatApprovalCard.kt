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
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.ChatService
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.component.TonalActionButton
import com.dhhxfggg.pjm.ui.component.asString
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.PjmSpacing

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
        Column(modifier = Modifier.padding(PjmSpacing.Roomy)) {
            Text(
                text = stringResource(R.string.chat_approval_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = scheme.onSecondaryContainer,
            )
            Spacer(Modifier.padding(top = PjmSpacing.Tight))
            Text(
                // 文案在组合期按当前语言解析：宿主基句/影响说明走资源，工具名与参数摘要原样保留
                text = request.description.asString(),
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSecondaryContainer,
            )
            Spacer(Modifier.padding(top = PjmSpacing.Hair))
            Text(
                text = request.impact.asString(),
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSecondaryContainer.copy(alpha = 0.8f),
            )
            // 要点清单：安装插件这类操作，用户要批准的不是参数而是**授权范围**，
            // 而那份清单在参数摘要里只会被截成 "manifest={..." 一行。
            // 放在 impact 之后、按钮之前：先说明可不可逆，再摊开具体范围，
            // 让「允许」按钮永远是这张卡上最后被看到的东西。
            if (request.highlights.isNotEmpty()) {
                Spacer(Modifier.padding(top = PjmSpacing.Tight))
                request.highlights.forEach { line ->
                    val resolved = line.asString()
                    if (resolved.isNotBlank()) {
                        Text(
                            text = "· " + resolved,
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSecondaryContainer,
                        )
                    }
                }
            }
            Spacer(Modifier.padding(top = PjmSpacing.Normal))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(PjmSpacing.Small),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TonalActionButton(
                    text = stringResource(R.string.chat_approval_allow),
                    onClick = onApprove,
                )
                if (request.canRemember) {
                    Spacer(Modifier.width(PjmSpacing.Hair))
                    TextActionButton(
                        text = stringResource(R.string.chat_approval_allow_session),
                        onClick = onApproveForSession,
                    )
                }
                Spacer(Modifier.width(PjmSpacing.Hair))
                TextActionButton(
                    text = stringResource(R.string.chat_approval_reject),
                    onClick = onReject,
                )
            }
        }
    }
}
