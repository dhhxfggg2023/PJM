package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.gate.AgentPolicy
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmSegmented
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.PjmIconSize
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.rememberIconPack
import com.dhhxfggg.pjm.ui.viewmodel.AiSettingsViewModel
import com.dhhxfggg.pjm.ui.viewmodel.PermissionScope

/**
 * 授权与工具页。
 *
 * 旧版这一组直接挂在 AI 首页，四档分段控件 + 工具清单 + 恢复默认
 * 占了整整一屏，把「记忆」「后台任务」挤到下面。拆成一页后，
 * 首页只留一个入口，这里专门回答「AI 到底能做什么」。
 */
@Composable
internal fun AiPermissionSettings(
    viewModel: AiSettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val iconPack = rememberIconPack()
    var showToolCatalog by remember { mutableStateOf(false) }
    var showResetConfirm by remember { mutableStateOf(false) }
    val resetDoneMsg = stringResource(R.string.ai_perm_reset_done)
    // 标签必须走字符串资源：此前写死为中文常量，英文界面下这里仍显示「每次询问/拒绝」。
    val askLabel = stringResource(R.string.ai_perm_label_ask)
    val denyLabel = stringResource(R.string.ai_perm_label_deny)

    Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        Text(
            text = stringResource(R.string.ai_page_permissions_intro),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = PjmSpacing.Large, vertical = PjmSpacing.Small),
        )
        SettingsCategory(title = stringResource(R.string.ai_group_permission)) {
            Text(
                text = stringResource(R.string.ai_perm_intro),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter, vertical = PjmSpacing.Tight),
            )
            PermissionRow(
                icon = iconPack.actionOpen,
                title = stringResource(R.string.ai_perm_read_title),
                description = stringResource(R.string.ai_perm_read_desc),
                access = state.policy.read,
                onSelect = { viewModel.setAccess(PermissionScope.Read, it) },
            )
            PermissionRow(
                icon = iconPack.actionRename,
                title = stringResource(R.string.ai_perm_modify_title),
                description = stringResource(R.string.ai_perm_modify_desc),
                access = state.policy.modify,
                onSelect = { viewModel.setAccess(PermissionScope.Modify, it) },
            )
            PermissionRow(
                icon = iconPack.actionDelete,
                title = stringResource(R.string.ai_perm_delete_title),
                description = stringResource(R.string.ai_perm_delete_desc),
                access = state.policy.delete,
                // 删除不给「允许」：不可逆的操作永远逐次确认
                options = listOf(askLabel, denyLabel),
                onSelect = { access -> viewModel.setAccess(PermissionScope.Delete, access) },
                dangerLast = true,
            )
            PermissionRow(
                icon = iconPack.actionSearch,
                title = stringResource(R.string.ai_perm_search_title),
                description = stringResource(R.string.ai_perm_search_desc),
                access = state.policy.search,
                onSelect = { viewModel.setAccess(PermissionScope.Search, it) },
            )
            // 工具清单：把「四档授权」底下到底有哪些能力摊开。
            // 它放在授权范围这一组里而不是单独一组，因为用户带着
            // 「这个开关到底管了什么」的疑问来到这里。
            SettingsButton(
                icon = iconPack.actionOpen,
                title = stringResource(R.string.ai_tool_catalog),
                description =
                    if (state.disabledTools.isEmpty()) {
                        stringResource(R.string.ai_tool_catalog_desc, state.tools.size)
                    } else {
                        stringResource(R.string.ai_tool_catalog_desc_count, state.tools.size, state.disabledTools.size)
                    },
                onClick = { showToolCatalog = true },
            )
            SettingsButton(
                icon = iconPack.actionRotate,
                title = stringResource(R.string.ai_perm_reset),
                description = stringResource(R.string.ai_perm_reset_desc),
                onClick = { showResetConfirm = true },
            )
        }
        Spacer(Modifier.height(PjmSpacing.Panel))
        SettingsBottomSpacer()
    }

    if (showToolCatalog) {
        ToolCatalogDialog(
            tools = state.tools,
            policy = state.policy,
            onToggle = viewModel::setToolEnabled,
            onEnableAll = viewModel::enableAllTools,
            onDismiss = { showToolCatalog = false },
        )
    }

    // ---- 恢复默认授权：一次改掉四档，也要二次确认 ----
    if (showResetConfirm) {
        PjmAeroDialog(
            onDismissRequest = { showResetConfirm = false },
            title = stringResource(R.string.ai_perm_reset),
            confirmButton = {
                PrimaryActionButton(
                    text = stringResource(R.string.ai_perm_reset_confirm),
                    onClick = {
                        showResetConfirm = false
                        viewModel.resetPolicy()
                        AppNoticeBus.info(title = resetDoneMsg)
                    },
                )
            },
            dismissButton = {
                TextActionButton(
                    text = stringResource(R.string.ai_cancel),
                    onClick = { showResetConfirm = false },
                )
            },
        ) {
            Text(
                text = stringResource(R.string.ai_perm_reset_confirm_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

/**
 * 一档授权：标题 + 说明 + 三档分段控件。
 *
 * 说明文字分两行写：「允许时会发生什么」「拒绝时会发生什么」。
 * 只写一面的开关，用户只能靠试才知道关掉之后是什么样。
 */
@Composable
private fun PermissionRow(
    icon: ImageVector,
    title: String,
    description: String,
    access: AgentPolicy.Access,
    onSelect: (AgentPolicy.Access) -> Unit,
    options: List<String> = emptyList(),
    dangerLast: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    // 调用方未指定时用本地化的三档标签；删除档只传两项。
    val labels =
        options.ifEmpty {
            listOf(
                stringResource(R.string.ai_perm_label_allow),
                stringResource(R.string.ai_perm_label_ask),
                stringResource(R.string.ai_perm_label_deny),
            )
        }
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.Normal, vertical = PjmSpacing.Compact)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier =
                    Modifier
                        .size(PjmSpacing.IconBox)
                        .clip(AppShapes.iconBox)
                        .background(scheme.primary.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = scheme.primary,
                    modifier = Modifier.size(PjmIconSize.Card),
                )
            }
            Spacer(Modifier.width(PjmSpacing.Roomy))
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Text(
            text = description,
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
            modifier = Modifier.padding(top = PjmSpacing.Tight),
        )
        val index =
            when {
                // 删除那一档只有两项：允许/询问/拒绝里它在 options 里是「每次询问 / 拒绝」
                labels.size == 2 -> if (access == AgentPolicy.Access.Deny) 1 else 0
                access == AgentPolicy.Access.Allow -> 0
                access == AgentPolicy.Access.Ask -> 1
                else -> 2
            }
        PjmSegmented(
            options = labels,
            selectedIndex = index,
            // 删除那一档不让选「允许」：这里把它映射回两个合法值
            onSelect = { picked ->
                if (labels.size == 2) {
                    onSelect(if (picked == 1) AgentPolicy.Access.Deny else AgentPolicy.Access.Ask)
                } else {
                    onSelect(
                        when (picked) {
                            0 -> AgentPolicy.Access.Allow
                            1 -> AgentPolicy.Access.Ask
                            else -> AgentPolicy.Access.Deny
                        },
                    )
                }
            },
            dangerIndex = if (dangerLast) labels.lastIndex else null,
            modifier = Modifier.padding(top = PjmSpacing.Compact),
        )
    }
}
