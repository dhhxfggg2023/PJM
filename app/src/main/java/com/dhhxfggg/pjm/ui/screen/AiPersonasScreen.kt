package com.dhhxfggg.pjm.ui.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.AiPersona
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.ui.component.DangerActionButton
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmEmptyState
import com.dhhxfggg.pjm.ui.component.PjmIconButton
import com.dhhxfggg.pjm.ui.component.PjmTextField
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.component.TonalActionButton
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.PresetLavender
import com.dhhxfggg.pjm.ui.theme.rememberIconPack
import com.dhhxfggg.pjm.ui.viewmodel.AiPersonasViewModel

/**
 * 人格管理页的**层内导航状态**，由设置页持有。
 *
 * 与 [com.dhhxfggg.pjm.ui.screen.aiproviders.AiProvidersNavState] 完全同构：本页不画顶栏，顶栏标题与返回键交给父级，
 * 否则屏幕上会出现两个返回箭头。
 *
 * @property detailId 正在编辑的人格 id；null 表示在列表层
 * @property detailTitle 详情页标题，供顶栏显示
 */
internal class AiPersonasNavState {
    var detailId by mutableStateOf<String?>(null)
    var detailTitle by mutableStateOf<String?>(null)

    /** 返回上一层；返回 true 表示「已处理」，父级不必再退出本页 */
    fun goBack(): Boolean {
        if (detailId == null) return false
        detailId = null
        detailTitle = null
        return true
    }
}

/**
 * 人格库：多份人格 + 默认指针。
 *
 * ### 两层结构（与模型服务页一致）
 *  - **列表页**：有哪些人格、默认是哪个 → 点一行进详情；
 *  - **详情页**：一份人格的名字、人格文本、硬规则、删除。
 *
 * ### 为什么人格要多份
 * 只用一份时，换一种说话方式就得覆盖原来的 —— 而人格是用户手写的东西，
 * 覆盖掉很难复原。多份之后切换只是换指针。思考强度、模型同理都挂在条目上。
 *
 * ### 与 AstrBot 的对应关系
 * AstrBot 的 `PersonaManager` 也是「列表 + 每份一个 system_prompt」，
 * 默认人格由 `get_default_persona_v3` 解析，并且**会话可以覆盖**。
 * 本项目对应：人格库（[com.dhhxfggg.pjm.domain.ai.AiPersonaBook]）+ 默认指针 +
 * `chat_sessions.personaId` 会话覆盖。没了 system_prompt 里的工具/Skills
 * 开关 —— 那是插件能力，本项目不做。
 */
@Composable
internal fun AiPersonasScreen(
    navState: AiPersonasNavState,
    viewModel: AiPersonasViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    // 详情页始终读列表里那一份的最新值：用快照的话，改完名字返回再点进来会看到旧名字。
    val detail = navState.detailId?.let { state.personaOf(it) }
    LaunchedEffect(detail?.displayName) {
        navState.detailTitle = detail?.displayName?.takeIf { it.isNotBlank() }
    }

    if (detail != null) {
        PersonaDetailPage(
            persona = detail,
            isDefault = detail.id == state.book.defaultId,
            canDelete = state.book.personas.size > 1,
            onSaveBody = { name, text, rules -> viewModel.saveBody(detail.id, name, text, rules) },
            onMakeDefault = { viewModel.setDefault(detail.id) },
            onDelete = {
                viewModel.delete(detail.id) { ok ->
                    if (ok) navState.goBack()
                }
            },
        )
    } else {
        PersonaListPage(
            personas = state.book.personas,
            defaultId = state.book.defaultId,
            onAdd = { viewModel.add { id -> navState.detailId = id } },
            onOpen = { navState.detailId = it.id },
            onSetDefault = { viewModel.setDefault(it.id) },
        )
    }
}

// ---------------------------------------------------------------------------
// 列表页
// ---------------------------------------------------------------------------

/**
 * 人格列表。
 *
 * 每张卡回答三个问题：**叫什么、是什么风格、是不是默认**。
 * 「默认」用主色描边 + 淡主色底标出来 —— 与模型服务页的「使用中」同一套视觉语言。
 */
@Composable
private fun PersonaListPage(
    personas: List<AiPersona>,
    defaultId: String,
    onAdd: () -> Unit,
    onOpen: (AiPersona) -> Unit,
    onSetDefault: (AiPersona) -> Unit,
) {
    val iconPack = rememberIconPack()

    Column(modifier = Modifier.fillMaxSize()) {
        if (personas.isEmpty()) {
            Box(modifier = Modifier.fillMaxWidth().weight(1f).padding(16.dp)) {
                PjmEmptyState(
                    icon = iconPack.persona,
                    title = stringResource(R.string.ai_personas_empty_title),
                    description = stringResource(R.string.ai_personas_empty_desc),
                    actionLabel = stringResource(R.string.ai_personas_add),
                    actionIcon = iconPack.actionPlus,
                    onAction = onAdd,
                )
            }
            SettingsBottomSpacer()
            return@Column
        }
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(personas, key = { it.id }) { persona ->
                PersonaCard(
                    persona = persona,
                    isDefault = persona.id == defaultId,
                    onClick = { onOpen(persona) },
                    onSetDefault = { onSetDefault(persona) },
                )
            }
            item(key = "add") {
                // 添加入口放在末尾：配好一份之后下一步通常就是再配一份，
                // 手指正好停在这一带。
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    // 它独立浮在卡片列表下面、没有容器可依附，纯文字会被当成正文。
                    // 用淡主色底给出「这是个控件」的外形，但不画边框。
                    TonalActionButton(
                        text = stringResource(R.string.ai_personas_add),
                        icon = iconPack.actionPlus,
                        onClick = onAdd,
                    )
                }
            }
        }
        SettingsBottomSpacer()
    }
}

/** 一份人格在列表里的卡片 */
@Composable
private fun PersonaCard(
    persona: AiPersona,
    isDefault: Boolean,
    onClick: () -> Unit,
    onSetDefault: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val iconPack = rememberIconPack()

    Card(
        modifier = Modifier.fillMaxWidth(),
        onClick = onClick,
        colors =
            CardDefaults.cardColors(
                containerColor =
                    if (isDefault) {
                        scheme.primaryContainer.copy(alpha = 0.42f)
                    } else {
                        scheme.surface.copy(alpha = 0.82f)
                    },
            ),
        border =
            BorderStroke(
                width = if (isDefault) 1.dp else 0.5.dp,
                color = if (isDefault) scheme.primary.copy(alpha = 0.45f) else scheme.outlineVariant,
            ),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 8.dp, top = 13.dp, bottom = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PersonaIconBox(isDefault)
            Spacer(Modifier.width(13.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = persona.name.ifBlank { stringResource(R.string.ai_personas_untitled) },
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = if (isDefault) scheme.primary else scheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (isDefault) {
                        Spacer(Modifier.width(8.dp))
                        PersonaBadge(stringResource(R.string.ai_personas_default))
                    }
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    text =
                        persona.persona.trim().ifBlank {
                            stringResource(R.string.ai_personas_no_style)
                        },
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (persona.hardRules.isNotEmpty()) {
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = stringResource(R.string.ai_personas_rule_count, persona.hardRules.size),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant.copy(alpha = 0.7f),
                    )
                }
            }
            // 右侧只留「设为默认」这唯一不用看细节就能做的决定 —— 与模型服务页同理。
            if (!isDefault) {
                PjmIconButton(
                    icon = iconPack.actionRadioChecked,
                    contentDescription = stringResource(R.string.ai_personas_set_default),
                    onClick = onSetDefault,
                )
            } else {
                Icon(
                    imageVector = iconPack.actionChevron,
                    contentDescription = null,
                    tint = scheme.onSurfaceVariant.copy(alpha = 0.35f),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

/**
 * 人格卡左侧的图标块 —— 与主页分类卡、模型服务卡同一套语言。
 *
 * 默认人格用主色渐变，其余用中性色：颜色本身就是「哪份在生效」的信号，
 * 不用读文字。
 */
@Composable
private fun PersonaIconBox(isDefault: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val base = if (isDefault) scheme.primary else PresetLavender
    Card(
        modifier = Modifier.size(PjmSpacing.IconBox),
        shape = AppShapes.iconBox,
        colors = CardDefaults.cardColors(containerColor = base.copy(alpha = if (isDefault) 0.9f else 0.28f)),
    ) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Icon(
                imageVector = rememberIconPack().persona,
                contentDescription = null,
                tint = if (isDefault) scheme.onPrimary else scheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/** 卡内小标签 */
@Composable
private fun PersonaBadge(text: String) {
    // 底色与字色必须是**同一套配色里成对的一对**（container / onContainer）。
    //
    // 旧实现是「主色 14% 透明底 + 主色字」：内置浅色下勉强能看，
    // 但深色模式（尤其开了动态取色）时 primary 本身就是浅蓝，
    // 浅蓝字压在浅蓝的 14% 上 —— 实测「默认」徽章几乎读不出来。
    //
    // 用 primaryContainer / onPrimaryContainer：这两个在明暗两套方案里
    // 都是「一深一浅」的配对，对比度天然达标。
    val scheme = MaterialTheme.colorScheme
    Card(
        shape = AppShapes.pill,
        colors = CardDefaults.cardColors(containerColor = scheme.primaryContainer),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = scheme.onPrimaryContainer,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
        )
    }
}

// ---------------------------------------------------------------------------
// 详情页
// ---------------------------------------------------------------------------

/**
 * 一份人格的详情与编辑。
 *
 * ### 为什么没有「保存」按钮以外的操作
 * 名字、人格、硬规则三类内容都保存到同一份人格里，用**一个**保存按钮：
 * 张三类都改完之后一次性写，比三个按钮分别写少两次磁盘写，
 * 也不会出现「名字存了、正文没存」的半成品状态。
 */
@Composable
private fun PersonaDetailPage(
    persona: AiPersona,
    isDefault: Boolean,
    canDelete: Boolean,
    onSaveBody: (String, String, List<String>) -> Unit,
    onMakeDefault: () -> Unit,
    onDelete: () -> Unit,
) {
    val iconPack = rememberIconPack()
    val scheme = MaterialTheme.colorScheme
    var name by remember(persona.id, persona.name) { mutableStateOf(persona.name) }
    var body by remember(persona.id, persona.persona) { mutableStateOf(persona.persona) }
    var rules by remember(persona.id, persona.hardRules) {
        mutableStateOf(persona.hardRules.joinToString("\n"))
    }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    val savedMsg = stringResource(R.string.ai_personas_saved)

    // 有没有改动过：没改动就禁用「保存」，点一下什么都不会发生的按钮
    // 比没有按钮更让人困惑。
    val parsedRules = remember(rules) { rules.split('\n').map { it.trim() }.filter { it.isNotEmpty() } }
    val dirty = name.trim() != persona.name || body != persona.persona || parsedRules != persona.hardRules

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(top = 4.dp),
    ) {
        // ---- 名字与内容 ----
        SettingsCategory(title = stringResource(R.string.ai_personas_section_body)) {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = PjmSpacing.CardPadding, vertical = 4.dp)) {
                PjmTextField(
                    value = name,
                    onValueChange = { name = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = stringResource(R.string.ai_personas_label_name),
                    supportingText = stringResource(R.string.ai_personas_desc_name),
                    singleLine = true,
                )
                Spacer(Modifier.height(10.dp))
                PjmTextField(
                    value = body,
                    onValueChange = { body = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = stringResource(R.string.ai_personas_label_style),
                    supportingText = stringResource(R.string.ai_personas_desc_style),
                    singleLine = false,
                    minLines = 5,
                    maxLines = 12,
                )
                Spacer(Modifier.height(10.dp))
                PjmTextField(
                    value = rules,
                    onValueChange = { rules = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = stringResource(R.string.ai_personas_label_rules),
                    supportingText = stringResource(R.string.ai_personas_desc_rules),
                    singleLine = false,
                    minLines = 2,
                    maxLines = 8,
                )
                Spacer(Modifier.height(12.dp))
                PrimaryActionButton(
                    text = stringResource(R.string.action_save),
                    enabled = dirty,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        onSaveBody(name.trim(), body, parsedRules)
                        AppNoticeBus.info(title = savedMsg)
                    },
                )
            }
        }

        // ---- 状态与操作 ----
        SettingsCategory(title = stringResource(R.string.ai_personas_section_actions)) {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp)) {
                Text(
                    text =
                        if (isDefault) {
                            stringResource(R.string.ai_personas_is_default_desc)
                        } else {
                            stringResource(R.string.ai_personas_not_default_desc)
                        },
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 8.dp, bottom = 4.dp),
                )
                if (!isDefault) {
                    // 次操作而不是主操作：这一页的主操作是上面的「保存」，
                    // 两个主色渐变按钮同屏时没有任何视觉线索说明哪个更重要。
                    // 「设为默认」是状态切换，与传输页的「停止」同档。
                    TonalActionButton(
                        text = stringResource(R.string.ai_personas_set_default),
                        icon = iconPack.actionCheck,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = onMakeDefault,
                    )
                    Spacer(Modifier.height(8.dp))
                }
                // 只剩一份时不许删：删完之后聊天就没有 system prompt 了。
                // 按钮置灰而不是隐藏 —— 隐藏会让人以为这个功能不存在。
                TextActionButton(
                    text = stringResource(R.string.ai_personas_delete),
                    icon = iconPack.actionDelete,
                    enabled = canDelete,
                    onClick = { showDeleteConfirm = true },
                )
                if (!canDelete) {
                    Text(
                        text = stringResource(R.string.ai_personas_delete_last_hint),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant.copy(alpha = 0.7f),
                        modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
                    )
                }
            }
        }

        SettingsBottomSpacer()
    }

    if (showDeleteConfirm) {
        PjmAeroDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = stringResource(R.string.ai_personas_delete_title),
            confirmButton = {
                DangerActionButton(
                    text = stringResource(R.string.ai_personas_delete_confirm),
                    onClick = {
                        showDeleteConfirm = false
                        onDelete()
                    },
                )
            },
            dismissButton = {
                TextActionButton(
                    text = stringResource(R.string.ai_cancel),
                    onClick = { showDeleteConfirm = false },
                )
            },
        ) {
            Text(
                text =
                    stringResource(
                        R.string.ai_personas_delete_desc,
                        persona.name.ifBlank { stringResource(R.string.ai_personas_untitled) },
                    ),
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurface,
            )
        }
    }
}
