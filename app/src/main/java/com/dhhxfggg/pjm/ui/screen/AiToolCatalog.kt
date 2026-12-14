package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.gate.AgentPolicy
import com.dhhxfggg.pjm.domain.ai.tool.AiActionClass
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmSwitch
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.viewmodel.AiSettingsViewModel

/**
 * 工具清单：**当前到底有哪些能力、各自现在是什么状态**。
 *
 * ### 为什么需要这一页
 * 授权范围只有四档（读 / 改 / 删 / 联网），它回答的是「这一类能不能做」。
 * 用户拿到的是一个笼统的「允许修改」，却不知道这一档底下到底藏着几个能力，
 * 也没法只关掉其中一个。这一页把那张清单摊开：每个能力的名字、属于哪一组、
 * 动作类别、以及**在现在这套授权下的实际结论**。
 *
 * ### 为什么名字保持英文
 * 那些名字就是模型调用时用的函数名。翻译成中文后，用户在这里看到的
 * 与聊天记录里「工具 list_cabinet 的结果」对不上号 —— 而排障正是他打开这一页的原因。
 *
 * ### 停用是真的拦截
 * 关掉一个开关不是「不在清单里推荐」，而是闸门直接拒绝（见 PolicyGate.decide）。
 * 文案里必须说清这一点，否则用户会以为这只是个界面上看不看的开关。
 */
@Composable
internal fun ToolCatalogDialog(
    tools: List<AiSettingsViewModel.ToolRow>,
    policy: AgentPolicy,
    onToggle: (String, Boolean) -> Unit,
    onEnableAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    val disabledCount = tools.count { it.disabled }
    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.ai_tool_catalog),
        confirmButton = {
            TextActionButton(text = stringResource(R.string.action_close), onClick = onDismiss)
        },
        dismissButton = {
            if (disabledCount > 0) {
                TextActionButton(
                    text = stringResource(R.string.ai_tool_enable_all),
                    onClick = onEnableAll,
                )
            }
        },
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text =
                    if (disabledCount > 0) {
                        stringResource(R.string.ai_tool_catalog_desc_count, tools.size, disabledCount)
                    } else {
                        stringResource(R.string.ai_tool_catalog_desc, tools.size)
                    },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = PjmSpacing.Small),
            )
            if (tools.isEmpty()) {
                Text(
                    text = stringResource(R.string.ai_tool_catalog_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                return@Column
            }
            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 380.dp),
                verticalArrangement = Arrangement.spacedBy(PjmSpacing.Micro),
            ) {
                // 按包分组：同一组的能力是一起装上、一起卸掉的，
                // 平铺成一长条会让「哪些是一伙的」彻底看不见
                tools.groupBy { it.packId }.forEach { (packId, group) ->
                    item(key = "pack-" + packId) {
                        Text(
                            text = packTitle(packId),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = PjmSpacing.Compact, bottom = PjmSpacing.Micro),
                        )
                    }
                    items(group, key = { it.name }) { row ->
                        ToolRowItem(
                            row = row,
                            policy = policy,
                            onToggle = { onToggle(row.name, it) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolRowItem(
    row: AiSettingsViewModel.ToolRow,
    policy: AgentPolicy,
    onToggle: (Boolean) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = PjmSpacing.Tight)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = row.name,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(PjmSpacing.Small))
            PjmSwitch(checked = !row.disabled, onCheckedChange = onToggle)
        }
        Text(
            // 两个轴必须分开说：开关是「你停用了它没有」，后面那句是「按当前授权会怎么裁决」。
            // 只写「只看列表 · 现在被拒绝」时，用户会以为那个开着的开关没生效。
            text = classLabel(row.actionClass) + " · " + verdictLabel(row, policy),
            style = MaterialTheme.typography.bodySmall,
            color =
                if (row.disabled) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f)
                },
            modifier = Modifier.padding(top = PjmSpacing.Micro),
        )
    }
}

/** 包标识 → 人话。认不出来的直接显示标识：它至少是真信息，而编一个名字会误导 */
@Composable
private fun packTitle(packId: String): String =
    when (packId) {
        "cabinet" -> stringResource(R.string.ai_tool_pack_cabinet)
        "settings" -> stringResource(R.string.ai_tool_pack_settings)
        "web" -> stringResource(R.string.ai_tool_pack_web)
        "diagnostics" -> stringResource(R.string.ai_tool_pack_diagnostics)
        "app_control" -> stringResource(R.string.ai_tool_pack_app_control)
        "plugin_authoring" -> stringResource(R.string.ai_tool_pack_plugin_authoring)
        "plugin_run" -> stringResource(R.string.ai_tool_pack_plugin_run)
        // 认不出来就显示标识本身：它至少是真信息，编一个名字会误导，
        // 而「这组是什么」正是用户打开这一页要问的问题。
        else -> packId
    }

@Composable
private fun classLabel(actionClass: AiActionClass): String =
    when (actionClass) {
        AiActionClass.READ_META -> stringResource(R.string.ai_tool_class_meta)
        AiActionClass.READ_CONTENT -> stringResource(R.string.ai_tool_class_read)
        AiActionClass.WRITE_CONTENT -> stringResource(R.string.ai_tool_class_write)
        AiActionClass.SETTINGS -> stringResource(R.string.ai_tool_class_settings)
        AiActionClass.DELETE -> stringResource(R.string.ai_tool_class_delete)
        AiActionClass.SYSTEM -> stringResource(R.string.ai_tool_class_system)
        AiActionClass.SEARCH -> stringResource(R.string.ai_tool_class_search)
        AiActionClass.DOWNLOAD -> stringResource(R.string.ai_tool_class_download)
        AiActionClass.SEND_OUT -> stringResource(R.string.ai_tool_class_send_out)
    }

/** 当前结论：停用优先于授权档位，与闸门的裁决顺序一致 */
@Composable
private fun verdictLabel(
    row: AiSettingsViewModel.ToolRow,
    policy: AgentPolicy,
): String {
    if (row.disabled) return stringResource(R.string.ai_tool_state_disabled)
    return when (policy.decisionFor(row.actionClass)) {
        AgentPolicy.Access.Allow -> stringResource(R.string.ai_tool_state_allow)
        AgentPolicy.Access.Ask -> stringResource(R.string.ai_tool_state_ask)
        AgentPolicy.Access.Deny -> stringResource(R.string.ai_tool_state_deny)
    }
}
