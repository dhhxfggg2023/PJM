package com.dhhxfggg.pjm.ui.screen

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.model.ChatMessageEntity
import com.dhhxfggg.pjm.data.model.ChatSessionEntity
import com.dhhxfggg.pjm.domain.ai.AiPersonaBook
import com.dhhxfggg.pjm.domain.ai.AiTokenUsage
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.ui.component.DangerActionButton
import com.dhhxfggg.pjm.ui.component.MarkdownContent
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmDivider
import com.dhhxfggg.pjm.ui.component.PjmEmptyState
import com.dhhxfggg.pjm.ui.component.PjmIconButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.IconPack
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.rememberIconPack
import com.dhhxfggg.pjm.ui.viewmodel.ChatViewModel
import kotlinx.coroutines.launch

/**
 * 聊天页。
 *
 * 状态全在 [ChatViewModel.UiState] 里；界面只负责把状态画出来。
 * 每个状态都有对应的界面（方案 §11.3），**不靠 Toast 说话**：
 * 未配置 / 空 / 生成中 / 成功 / 不可用 / 失败 各自可辨。
 */
@Composable
fun ChatScreen(
    bottomPadding: Dp = 0.dp,
    onOpenSettings: () -> Unit = {},
    viewModel: ChatViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val sessions by viewModel.sessions.collectAsStateWithLifecycle()
    // 流式正文单独一个流：token 到达只重组这一处
    val streaming by viewModel.streaming.collectAsStateWithLifecycle()
    val iconPack = rememberIconPack()
    val listState = rememberLazyListState()
    var showSessionList by remember { mutableStateOf(false) }
    var showPersonaPicker by remember { mutableStateOf(false) }

    // 回到聊天页时重读一次配置：用户可能刚在设置页换了服务或换了模型。
    // VM 是 hiltViewModel()（作用域到导航条目），切 Tab 回来时**不会**重建 ——
    // 只靠 init 里那次 refresh 的话，顶栏会一直显示上一个模型。
    androidx.lifecycle.compose.LifecycleResumeEffect(viewModel) {
        viewModel.refresh()
        onPauseOrDispose { }
    }

    // 输入框内容提到这一层：示例卡点击时要**填入**输入框，
    // 而不是直接发出去 —— 用户看到一句示例就自动发出去，
    // 会觉得应用替自己说了话。
    var inputText by remember { mutableStateOf("") }

    // 贴底判定：用户正在看底部时才自动跟着滚
    val atBottom by remember {
        derivedStateOf {
            val last =
                listState.layoutInfo.visibleItemsInfo
                    .lastOrNull()
                    ?.index ?: 0
            val total = listState.layoutInfo.totalItemsCount
            last >= total - 1
        }
    }

    // 新消息到达时滚到底：用户只关心最后一条。
    // 但**只在贴底时**滚 —— 用户往上翻看历史时，不该被强行拽回底部。
    //
    // 目标索引是**列表的最后一项**，不是「消息的条数 - 1」：
    // 列表尾部还可能有正在流式的那一条、思考指示器、错误行。
    // 只按消息数算，流式时会停在最后一条**已完成**的消息上，
    // 正在生成的内容反而在屏幕外 —— 用户看到的是「卡住了」。
    LaunchedEffect(state.messages.size, streaming.isNotEmpty(), state.isBusy, state.error) {
        if (state.messages.isNotEmpty() && atBottom) {
            val lastIndex =
                listState.layoutInfo.totalItemsCount - 1
            if (lastIndex >= 0) {
                listState.animateScrollToItem(lastIndex)
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(bottom = bottomPadding),
    ) {
        ChatTopBar(
            iconPack = iconPack,
            modelLabel = state.modelLabel,
            providerLabel = state.providerLabel,
            personaLabel = state.personaLabel,
            onNewSession = viewModel::newSession,
            onOpenSessions = { showSessionList = true },
            onOpenPersonas = { showPersonaPicker = true },
        )
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when {
                // 未配置 AI 服务：给明确出口，而不是让人对着禁用输入框发呆
                !state.configured ->
                    Box(modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp), contentAlignment = Alignment.Center) {
                        PjmEmptyState(
                            icon = iconPack.stateWarning,
                            title = stringResource(R.string.chat_not_configured_title),
                            description = stringResource(R.string.chat_not_configured_desc),
                            actionLabel = stringResource(R.string.chat_go_settings),
                            actionIcon = iconPack.settings,
                            onAction = onOpenSettings,
                        )
                    }

                // 配置齐了但服务不可用：原因各不同，一律引导去设置
                state.unavailable != null ->
                    Box(modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp), contentAlignment = Alignment.Center) {
                        PjmEmptyState(
                            icon = iconPack.stateWarning,
                            title = stringResource(R.string.chat_unavailable_title),
                            description = state.unavailable,
                            actionLabel = stringResource(R.string.chat_go_settings),
                            actionIcon = iconPack.settings,
                            onAction = onOpenSettings,
                        )
                    }

                // 已配置但还没有对话：给示例问题，别让人自己想第一句
                state.isEmpty ->
                    EmptyChatPrompts(iconPack = iconPack, onPick = { inputText = it })

                else ->
                    Box(modifier = Modifier.fillMaxSize()) {
                        val copyCode = rememberCopyAction()
                        // 连续的同名工具回执合成一组显示。
                        //
                        // ### 为什么必须合
                        // 模型排查问题时会把同一个工具连着调很多次
                        // （换个 keyword、换个行数再查一遍）。实测一次排查
                        // 连出 10 行一模一样的「工具 read_app_log 的结果」——
                        // 每行都只是一个可展开的壳，整屏被这些壳占满，
                        // 真正的答案被顶到屏幕外。
                        //
                        // 合成一组后：一行「工具 read_app_log ×10」，点开是 10 段原始输出。
                        // 信息一条没少，但视觉上只占一行。
                        val displayItems = remember(state.messages) { groupToolRuns(state.messages) }
                        // 最后一条**助手**消息（不是最后一条消息：尾部可能有工具回执）。
                        // 实时用量只该挂在它身上，不能挂到历史回答上。
                        val lastAssistantId =
                            remember(state.messages) {
                                state.messages.lastOrNull { it.role == ChatViewModel.ROLE_ASSISTANT }?.id
                            }
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize().padding(horizontal = PjmSpacing.ScreenGutter),
                            contentPadding = PaddingValues(vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            items(
                                items = displayItems,
                                key = { it.key },
                                // contentType 让 Compose 知道哪些项可以复用：
                                // 结构不同的项不能复用（否则会把用户气泡的约束套到模型消息上）。
                                contentType = { it.contentType },
                            ) { item ->
                                when (item) {
                                    is ChatDisplayItem.Single ->
                                        MessageBubble(
                                            message = item.message,
                                            iconPack = iconPack,
                                            liveUsage = state.lastUsage,
                                            liveRounds = state.lastRounds,
                                            lastAssistantId = lastAssistantId,
                                            onRegenerate = viewModel::regenerate,
                                            onCopyCode = copyCode,
                                        )

                                    is ChatDisplayItem.ToolGroup ->
                                        ToolResultGroup(
                                            messages = item.messages,
                                            iconPack = iconPack,
                                        )
                                }
                            }
                            if (streaming.isNotEmpty()) {
                                item(key = "streaming", contentType = "streaming") {
                                    StreamingBubble(text = streaming, onCopyCode = copyCode)
                                }
                            }
                            if (state.isBusy && streaming.isEmpty()) {
                                item(key = "thinking", contentType = "thinking") { ThinkingBubble() }
                            }
                            state.error?.let { error ->
                                item(key = "error", contentType = "error") {
                                    ErrorRow(error = error, iconPack = iconPack)
                                }
                            }
                        }

                        // 「回到底部」：用户往上翻了才出现
                        if (!atBottom) {
                            val scope = rememberCoroutineScope()
                            ScrollToBottomButton(
                                iconPack = iconPack,
                                onClick = {
                                    scope.launch {
                                        val lastIndex = listState.layoutInfo.totalItemsCount - 1
                                        if (lastIndex >= 0) {
                                            listState.animateScrollToItem(lastIndex)
                                        }
                                    }
                                },
                                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp),
                            )
                        }
                    }
            }
        }

        ChatInputBar(
            enabled = state.configured && !state.isBusy,
            busy = state.isBusy,
            text = inputText,
            onTextChange = { inputText = it },
            iconPack = iconPack,
            onSend = viewModel::send,
            onStop = viewModel::stop,
        )
    }

    if (showSessionList) {
        ChatSessionDialog(
            sessions = sessions,
            currentSessionId = state.sessionId,
            iconPack = iconPack,
            onOpen = viewModel::openSession,
            onDelete = viewModel::deleteSession,
            onClearAll = viewModel::clearAll,
            onDismiss = { showSessionList = false },
        )
    }

    if (showPersonaPicker) {
        PersonaPickerDialog(
            book = state.personaBook,
            sessionPersonaId = state.sessionPersonaId,
            iconPack = iconPack,
            onPick = { personaId ->
                viewModel.setSessionPersona(personaId)
                showPersonaPicker = false
            },
            onDismiss = { showPersonaPicker = false },
        )
    }
}

/**
 * 顶栏：标题 + 当前模型与人格 + 会话列表入口 + 新建会话。
 *
 * ### 为什么标题下面要写当前模型
 * 「现在是哪个模型在回答」是聊天页最该回答的问题之一，而它原来在任何地方都看不到 ——
 * 用户切换服务、切换模型、思考强度之后，界面上**没有任何反馈**，
 * 只有回答风格变了。真出了问题（选错模型、选了个嵌入模型）也没法当场发现。
 *
 * 放成标题下的**小字副标题**而不是独占一行：它是常驻信息，
 * 占一整行会把聊天内容顶下去；小字在扫视时能读到，又不会抢戏。
 *
 * ### 人格为什么也在副标题里，而且可点
 * 人格是**最容易忘记自己设过什么**的配置：设完之后界面上没有任何痕迹，
 * 用户只会觉得「这个 AI 今天说话怪怪的」。写进副标题是让它常驻可见；
 * 点一下就切换到另一个，不用跑进设置页 —— 换人格是**对话级**的操作，
 * 离开聊天页去改，回来上下文还得重新找。
 */
@Composable
private fun ChatTopBar(
    iconPack: IconPack,
    modelLabel: String,
    providerLabel: String,
    personaLabel: String,
    onNewSession: () -> Unit,
    onOpenSessions: () -> Unit,
    onOpenPersonas: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                // 状态栏高度必须让出来：ChatScreen 自己不画 Scaffold，
                // 没有这行标题就会画到状态栏底下，被时间和电量图标压住
                // （实测就是这样，「聊天」两个字和「16:05」叠在一起）。
                .statusBarsPadding()
                .padding(start = PjmSpacing.ScreenGutter, end = 8.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.chat_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
            if (modelLabel.isNotBlank()) {
                // 单行 + 省略：模型名可能很长（`codearts/deepseek-v4.1-flash-1017`），
                // 换行会把顶栏撑高，顶掉第一条消息。
                Text(
                    text = if (providerLabel.isNotBlank()) "$providerLabel · $modelLabel" else modelLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        // 人格 chip：点开切换。
        // 用 chip 而不是再放一个图标按钮 —— 顶栏右侧已经有两个图标，
        // 第三个会挤成一条；而人格是「当前状态」，与那两个「动作」不是一类东西。
        //
        // 名字为空时显示「未命名」而**不是隐藏整块**：人格没起名是很常见的情形
        // （直接写风格就开始用），隐藏掉等于用户切了人格却看不到任何痕迹。
        PersonaChip(
            label = personaLabel.ifBlank { stringResource(R.string.ai_personas_untitled) },
            iconPack = iconPack,
            onClick = onOpenPersonas,
        )
        Spacer(Modifier.width(4.dp))
        PjmIconButton(
            icon = iconPack.actionMore,
            contentDescription = stringResource(R.string.ai_action_sessions),
            onClick = onOpenSessions,
        )
        PjmIconButton(
            icon = iconPack.actionNewChat,
            contentDescription = stringResource(R.string.chat_new_session),
            onClick = onNewSession,
        )
    }
}

/**
 * 顶栏上的人格标签。
 */
@Composable
private fun PersonaChip(
    label: String,
    iconPack: IconPack,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = AppShapes.pill,
        color = scheme.surfaceVariant.copy(alpha = 0.45f),
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = iconPack.persona,
                contentDescription = null,
                tint = scheme.onSurfaceVariant.copy(alpha = 0.75f),
                modifier = Modifier.size(12.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * 切换这个对话的人格。
 *
 * ### 只有一份人格时不显示弹窗
 * 那时唯一的选择是「跟随默认」，而当前生效的也正是它 ——
 * 弹窗里只有一个已选中的选项，纯属多余。（入口本身会被上层隐藏。）
 *
 * ### 「跟随默认」为什么单独一行
 * 它是**不指定**，与「指定某一份」是两种语义：默认人格以后改了，
 * 跟随的对话跟着变，指定过的不会。混在一起用户没法表达这个区别。
 */
@Composable
private fun PersonaPickerDialog(
    book: AiPersonaBook,
    sessionPersonaId: String?,
    iconPack: IconPack,
    onPick: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme

    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.chat_persona_dialog_title),
        confirmButton = {
            TextActionButton(text = stringResource(R.string.ai_cancel), onClick = onDismiss)
        },
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = stringResource(R.string.chat_persona_dialog_desc),
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))
            LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                item(key = "follow") {
                    PersonaOptionRow(
                        icon = iconPack.persona,
                        title = stringResource(R.string.chat_persona_follow_default),
                        // 把「默认者是谁」写出来：否则选了「跟随默认」之后
                        // 用户不知道实际生效的是哪一份。
                        subtitle =
                            book.resolve(null).let {
                                it.name.ifBlank { it.persona.trim() }.ifBlank {
                                    stringResource(R.string.ai_personas_untitled)
                                }
                            },
                        selected = sessionPersonaId == null,
                        onClick = { onPick(null) },
                    )
                }
                items(book.personas, key = { it.id }) { persona ->
                    PersonaOptionRow(
                        icon = iconPack.persona,
                        title = persona.name.ifBlank { stringResource(R.string.ai_personas_untitled) },
                        subtitle = persona.persona.trim().ifBlank { null },
                        trailing =
                            if (persona.id == book.defaultId) {
                                stringResource(R.string.ai_personas_default)
                            } else {
                                null
                            },
                        selected = persona.id == sessionPersonaId,
                        onClick = { onPick(persona.id) },
                    )
                }
            }
        }
    }
}

/** 人格弹窗里的一行 */
@Composable
private fun PersonaOptionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String?,
    selected: Boolean,
    onClick: () -> Unit,
    trailing: String? = null,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(AppShapes.inner)
                .clickable(onClick = onClick)
                .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (selected) scheme.primary else scheme.onSurfaceVariant.copy(alpha = 0.7f),
            modifier = Modifier.size(17.dp),
        )
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) scheme.primary else scheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant.copy(alpha = 0.75f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (trailing != null) {
            Text(
                text = trailing,
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant.copy(alpha = 0.6f),
            )
            Spacer(Modifier.width(6.dp))
        }
        if (selected) {
            Icon(
                imageVector = rememberIconPack().actionCheck,
                contentDescription = null,
                tint = scheme.primary,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

/**
 * 聊天列表里的一行。
 *
 * 消息本身是一种；连续的同名工具回执合成 [ToolGroup] 是另一种 ——
 * 否则一次排查能连出十行「工具 read_app_log 的结果」，整屏都是壳。
 */
private sealed interface ChatDisplayItem {
    /** LazyColumn 的稳定 key */
    val key: String

    /** LazyColumn 的 contentType（结构不同的项不能复用） */
    val contentType: String

    /** 单独一条消息 */
    data class Single(
        val message: ChatMessageEntity,
    ) : ChatDisplayItem {
        override val key: String = "m-${message.id}"
        override val contentType: String = message.role
    }

    /** 连续的同名工具回执 */
    data class ToolGroup(
        val toolName: String,
        val messages: List<ChatMessageEntity>,
    ) : ChatDisplayItem {
        override val key: String = "tg-${messages.first().id}"
        override val contentType: String = "tool-group"
    }
}

/**
 * 把消息列表里**连续且同名**的工具回执合成一组。
 *
 * 只合成紧挨着的同一种工具：中间夹了别的东西就断开 ——
 * 否则「先查清单、再看日志、又查清单」会被合成一组，
 * 时间的先后顺序就丢了。
 */
private fun groupToolRuns(messages: List<ChatMessageEntity>): List<ChatDisplayItem> {
    val out = mutableListOf<ChatDisplayItem>()
    var run = mutableListOf<ChatMessageEntity>()
    var runName: String? = null

    fun flushRun() {
        if (run.isEmpty()) return
        val name = runName
        if (name != null && run.size > 1) {
            out.add(ChatDisplayItem.ToolGroup(toolName = name, messages = run.toList()))
        } else {
            run.forEach { out.add(ChatDisplayItem.Single(it)) }
        }
        run = mutableListOf()
        runName = null
    }

    messages.forEach { message ->
        val isTool = message.role == ChatViewModel.ROLE_TOOL
        if (isTool) {
            val name = message.toolName.orEmpty()
            if (runName != null && runName != name) flushRun()
            runName = name
            run.add(message)
        } else {
            flushRun()
            out.add(ChatDisplayItem.Single(message))
        }
    }
    flushRun()
    return out
}

/**
 * 一组连续的同名工具回执。
 *
 * 折叠时只占一行「工具 read_app_log ×10」；展开后按顺序列出每一段的原始输出。
 * 每段仍各自限高可滚 —— 一次贴几百行会把列表撑爆。
 */
@Composable
private fun ToolResultGroup(
    messages: List<ChatMessageEntity>,
    iconPack: IconPack,
) {
    val scheme = MaterialTheme.colorScheme
    var expanded by remember(messages.first().id) { mutableStateOf(false) }
    val toolName = messages.first().toolName.orEmpty()

    Column(modifier = Modifier.fillMaxWidth()) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = AppShapes.inner,
            color = scheme.surfaceVariant.copy(alpha = 0.22f),
        ) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clickable { expanded = !expanded }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = if (expanded) iconPack.actionChevronDown else iconPack.actionChevron,
                    contentDescription = null,
                    tint = scheme.onSurfaceVariant.copy(alpha = 0.6f),
                    modifier = Modifier.size(14.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.chat_tool_group, toolName, messages.size),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (expanded) {
            messages.forEachIndexed { index, message ->
                Spacer(Modifier.height(6.dp))
                Text(
                    text = stringResource(R.string.chat_tool_group_item, index + 1, messages.size),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant.copy(alpha = 0.65f),
                    modifier = Modifier.padding(start = 4.dp, bottom = 2.dp),
                )
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = AppShapes.inner,
                    color = scheme.surface.copy(alpha = 0.82f),
                    border = BorderStroke(0.5.dp, scheme.outlineVariant),
                ) {
                    Text(
                        text = message.content,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                        color = scheme.onSurfaceVariant,
                        modifier =
                            Modifier
                                .heightIn(max = 260.dp)
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                    )
                }
            }
        }
    }
}

/**
 * 首屏示例问题。
 *
 * ### 为什么不是「居中一个大图标 + 几句话」
 * 聊天页首屏的空白本来是最显眼的位置。上一版把图标和标题居中摆在正中、
 * 示例均匀铺开，看起来像一张「还没有内容」的占位页 —— 用户读完标题就卡住，
 * 不知道该干什么，也不会意识到那几条是**可以点的**。
 *
 * 现在改成：顶部一段引导（图标 + 标题 + 一句说明「点一条填进输入框」），
 * 下面三条示例做成**带箭头的行卡片**，一眼看出是可点的入口。
 * 下方用 weight 把内容顶到偏上位置，而不是整块居中 ——
 * 居中会让它和底部输入框之间留出一大段死白。
 */
@Composable
private fun EmptyChatPrompts(
    iconPack: IconPack,
    onPick: (String) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(24.dp))
        Box(
            modifier =
                Modifier
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.linearGradient(
                            listOf(
                                MaterialTheme.colorScheme.primaryContainer,
                                MaterialTheme.colorScheme.secondaryContainer,
                            ),
                        ),
                    ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = iconPack.stateSparkle,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(30.dp),
            )
        }
        Spacer(Modifier.height(14.dp))
        Text(
            text = stringResource(R.string.chat_empty_title),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = stringResource(R.string.chat_empty_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(20.dp))
        ChatViewModel.SAMPLE_PROMPTS.forEach { prompt ->
            Surface(
                shape = AppShapes.inner,
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.82f),
                border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                        .clickable { onPick(prompt) },
            ) {
                Row(
                    modifier = Modifier.padding(start = 14.dp, end = 10.dp, top = 12.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = prompt,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        imageVector = iconPack.actionChevron,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
        Spacer(Modifier.weight(1f))
    }
}

/**
 * 一条消息的气泡。
 *
 * 三种来源各有各的样子，用户一眼能分清「我说的话」「模型的话」「工具的输出」：
 *  - 用户：右对齐、主色容器、圆角只削右上右下（像「我说出去的」）；
 *  - 模型：左对齐、普通表面容器、**不设宽度上限**；
 *  - 工具：左对齐、描边卡片、**没有气泡形状** —— 它是系统回执，不是对话。
 *
 * 工具输出单独成样式是必要的：它和模型的话混在一起时，
 * 用户会以为模型自己读到了那些数据。
 *
 * ### 为什么模型消息**不设宽度上限**
 * 模型回答经常是代码块、表格、步骤清单 —— 挤在 300dp 里要横向滚动才能看全，
 * 而消息区本来就有整屏的宽度可用。窄屏上限制宽度是为了气泡形状好看，
 * 但代价是**内容读不了**，不值当。
 */
@Composable
private fun MessageBubble(
    message: ChatMessageEntity,
    iconPack: IconPack,
    /** 这一轮刚要到的用量（消息刚落库、还没被重新读回时的兜底） */
    liveUsage: AiTokenUsage? = null,
    liveRounds: Int = 1,
    /** 最后一条助手消息的 id：只有它能用 liveUsage 兜底 */
    lastAssistantId: Long? = null,
    onRegenerate: (Long) -> Unit = {},
    onCopyCode: (String) -> Unit = {},
) {
    val scheme = MaterialTheme.colorScheme
    when (message.role) {
        ChatViewModel.ROLE_USER ->
            Box(modifier = Modifier.fillMaxWidth()) {
                Surface(
                    modifier = Modifier.align(Alignment.TopEnd).widthIn(max = 300.dp),
                    shape =
                        RoundedCornerShape(
                            topStart = 16.dp,
                            topEnd = 4.dp,
                            bottomEnd = 16.dp,
                            bottomStart = 16.dp,
                        ),
                    color = scheme.primaryContainer,
                ) {
                    Text(
                        text = message.content,
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                }
            }

        ChatViewModel.ROLE_TOOL ->
            Column(modifier = Modifier.fillMaxWidth()) {
                // 工具回执默认**折叠成一行**。
                //
                // ### 为什么必须折叠
                // 工具输出是给模型看的原始数据：`list_cabinet` 会把整个清单的
                // JSON 吐出来，`read_app_log` 更是一次几百行。
                // 全部铺在聊天流里时，一屏被一块日志占满、真正的对话被顶到
                // 几千像素之外（实测截图里就是这样，用户只看到一片滚动日志）。
                //
                // 而且这些内容用户**不需要读**：他要的是模型的结论。
                // 所以默认收起，想看原始数据再点开。
                var expanded by remember(message.id) { mutableStateOf(false) }
                val lineCount = remember(message.content) { message.content.count { it == '\n' } + 1 }
                // 收纳行本身也要有**容器**：纯文字悬在消息流里时，
                // 它和模型正文的段落长得一样，用户读不出「这是系统回执」。
                // 用虚线感的淡描边 + 极淡底色，与模型气泡（实心 surface）区分开。
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = AppShapes.inner,
                    color = scheme.surfaceVariant.copy(alpha = 0.22f),
                ) {
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .clickable { expanded = !expanded }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = if (expanded) iconPack.actionChevronDown else iconPack.actionChevron,
                            contentDescription = null,
                            tint = scheme.onSurfaceVariant.copy(alpha = 0.6f),
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.chat_tool_result, message.toolName.orEmpty()),
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = stringResource(R.string.chat_tool_lines, lineCount),
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.onSurfaceVariant.copy(alpha = 0.6f),
                        )
                    }
                }
                if (expanded) {
                    Spacer(Modifier.height(4.dp))
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = AppShapes.inner,
                        color = scheme.surface.copy(alpha = 0.82f),
                        border = androidx.compose.foundation.BorderStroke(0.5.dp, scheme.outlineVariant),
                    ) {
                        Text(
                            text = message.content,
                            style = MaterialTheme.typography.bodySmall,
                            // 等宽字体：工具输出是 JSON / 日志，比例字体看不清结构
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                            color = scheme.onSurfaceVariant,
                            // 展开后仍然限高并可滚：一次贴几百行会把列表撑爆
                            modifier =
                                Modifier
                                    .heightIn(max = 260.dp)
                                    .verticalScroll(rememberScrollState())
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                        )
                    }
                }
            }

        else ->
            Column(modifier = Modifier.fillMaxWidth()) {
                // 思考过程**独立成卡**、放在答案气泡外面。
                //
                // ### 为什么不能塞进同一个气泡里
                // 上一版把折叠的「思考过程」行放在答案正文的**同一个** Surface 里。
                // 视觉后果很具体：折叠时那一行只有「思考过程」四个字，
                // 紧跟着下面就是答案正文 —— 读起来是「思考过程：」**引出**了
                // 下面那段话，而下面那段其实是**答案**。实测截图里用户
                // 会把英文答案当成思考内容的延续。
                //
                // 拆成两张卡 + 卡间距之后，「上面是附加信息、下面是正文」
                // 的层级靠形状就能立住，不依赖分隔线这种弱信号。
                message.reasoning?.takeIf { it.isNotBlank() }?.let { reasoning ->
                    ReasoningBlock(reasoning = reasoning, iconPack = iconPack)
                    Spacer(Modifier.height(6.dp))
                }
                Surface(
                    modifier = Modifier.align(Alignment.Start),
                    shape =
                        RoundedCornerShape(
                            topStart = 4.dp,
                            topEnd = 16.dp,
                            bottomEnd = 16.dp,
                            bottomStart = 16.dp,
                        ),
                    color = scheme.surface.copy(alpha = 0.9f),
                    border = androidx.compose.foundation.BorderStroke(0.5.dp, scheme.outlineVariant),
                ) {
                    Column {
                        MarkdownBody(text = message.content, onCopyCode = onCopyCode)
                        MessageActions(
                            content = message.content,
                            iconPack = iconPack,
                            // 用量优先取**这条消息自己落库的值** ——
                            // 它是历史消息的唯一真相，切会话、重启后都还在。
                            usage =
                                message.toTokenUsage()
                                    // 兜底：刚落库的那一刻消息还没读回来时，
                                    // 用这一轮的实时值，避免短暂地不显示。
                                    ?: liveUsage?.takeIf { message.id == lastAssistantId },
                            rounds = message.requestRounds.takeIf { it > 0 } ?: liveRounds,
                            onRegenerate = { onRegenerate(message.id) },
                        )
                    }
                }
            }
    }
}

/**
 * 从落库的消息里取 token 用量。
 *
 * 全 0 视为「没有统计」（老消息、或服务端没给 usage），返回 null 让界面不显示 ——
 * 「消耗了 0 个 token」和「不知道消耗了多少」是两件事，不能混。
 */
private fun ChatMessageEntity.toTokenUsage(): AiTokenUsage? {
    if (promptTokens <= 0 && completionTokens <= 0) return null
    return AiTokenUsage(
        promptTokens = promptTokens,
        completionTokens = completionTokens,
        reasoningTokens = reasoningTokens,
        cachedTokens = cachedTokens,
    )
}

/**
 * 消息下方的动作行。
 *
 * ### 为什么动作行**在气泡里**而不是外面
 * 放在气泡外会和别的消息对齐，看起来像独立的按钮；
 * 放在气泡内、贴着正文下沿，读起来是「这条消息的操作」，
 * 而不是「整屏的操作」。
 *
 * ### 为什么默认**淡**到几乎看不见
 * 复制和重生成是**偶尔**用的操作，平时占位置只会碍眼。
 * 所以整行只留一点透明度的图标，点了才有明确的反馈（提示条）。
 *
 * ### token 用量放在这一行最右边
 * 它和「复制 / 重生成」是同一类东西：都是**这条回答的元信息**，
 * 平时不用看，需要时能找到。放在正文里会打断阅读；
 * 单独一行又太占地方。放在动作行右端、用更小的字号，刚好。
 */
@Composable
private fun MessageActions(
    content: String,
    iconPack: IconPack,
    usage: AiTokenUsage? = null,
    rounds: Int = 1,
    onRegenerate: (() -> Unit)? = null,
) {
    val copy = rememberCopyAction()
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 10.dp, end = 6.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PjmIconButton(
            icon = iconPack.actionCopy,
            contentDescription = stringResource(R.string.ai_action_copy),
            onClick = { copy(content) },
        )
        if (onRegenerate != null) {
            PjmIconButton(
                icon = iconPack.actionRotate,
                contentDescription = stringResource(R.string.ai_action_regenerate),
                onClick = onRegenerate,
            )
        }
        if (usage != null) {
            Spacer(Modifier.weight(1f))
            UsageBadge(usage = usage, rounds = rounds)
        }
    }
}

/**
 * token 用量标签。
 *
 * ### 为什么显示「输入 + 输出」而不是一个总数
 * 总数看不出问题出在哪。输入巨大说明**历史太长**（该开新会话了），
 * 输出巨大说明模型在长篇大论（可以要求它简短）。两种情况该做的事完全不同。
 *
 * ### 为什么还要显示缓存命中
 * 这是**最省钱**的一项：命中部分通常按 1/10 甚至更低计价。
 * 一次带工具调用的排查，输入动辄上万 token，其中大部分是重复的历史 ——
 * 只看「输入 11736」用户只会觉得贵；标出「其中 9000 命中缓存」才说明
 * 钱花得比看上去少。反过来，命中率为 0 也值得看见（说明这个服务不缓存，
 * 或历史在频繁变化），用户据此可以决定要不要开新会话。
 *
 * 服务端不报缓存字段时（多数网关）就不显示这一项 —— **不估算**。
 *
 * ### 为什么带轮数
 * 一次问答发 9 次请求，用户看到输入 token 是单次的十倍时会以为被坑了。
 * 标出「×9 轮」之后，那些输入是**九段工具结果依次回喂**的结果 ——
 * 这是 agent 的固有成本，不是 bug。不说清楚就成了信任问题。
 */
@Composable
private fun UsageBadge(
    usage: AiTokenUsage,
    rounds: Int,
) {
    val scheme = MaterialTheme.colorScheme
    // 分三段拼：输入（含缓存明细）、输出、轮数。缺哪段就不拼哪段，
    // 而不是用 0 占位 —— 「没有这项数据」和「这项是 0」必须能区分。
    val parts =
        buildList {
            if (usage.hasCache) {
                add(stringResource(R.string.chat_usage_cached, usage.promptTokens, usage.cachedTokens))
            } else {
                add(stringResource(R.string.chat_usage_prompt, usage.promptTokens))
            }
            add(stringResource(R.string.chat_usage_completion, usage.completionTokens))
            if (rounds > 1) add(stringResource(R.string.chat_usage_rounds, rounds))
        }
    Text(
        text = parts.joinToString(" · "),
        style = MaterialTheme.typography.labelSmall,
        color = scheme.onSurfaceVariant.copy(alpha = 0.55f),
        modifier = Modifier.padding(end = 6.dp),
    )
}

/**
 * 正在流式生成的模型消息。
 *
 * 与已完成的模型消息**同一个渲染路径**（[MarkdownBody]）——
 * 否则会出现「生成完的那一刻版式突变」，用户会以为出了什么错。
 */
@Composable
private fun StreamingBubble(
    text: String,
    onCopyCode: (String) -> Unit = {},
) {
    val scheme = MaterialTheme.colorScheme
    Box(modifier = Modifier.fillMaxWidth()) {
        Surface(
            modifier = Modifier.align(Alignment.TopStart),
            shape =
                RoundedCornerShape(
                    topStart = 4.dp,
                    topEnd = 16.dp,
                    bottomEnd = 16.dp,
                    bottomStart = 16.dp,
                ),
            color = scheme.surface.copy(alpha = 0.9f),
            border = androidx.compose.foundation.BorderStroke(0.5.dp, scheme.outlineVariant),
        ) {
            MarkdownBody(text = text, onCopyCode = onCopyCode)
        }
    }
}

/**
 * 推理过程：默认**折叠**。
 *
 * ### 为什么默认折叠
 * 推理过程往往比正文还长，而且大多数用户不关心。
 * 摊开会让回答变成两倍长度，用户要自己找哪段是答案。
 * 折叠起来只留一行「思考过程」，想看的人点开。
 *
 * ### 为什么它是**独立的一张卡**
 * 它不放在答案气泡里（见 [MessageBubble] 的注释）：折叠时只有一行字，
 * 挤在答案气泡顶部会被读成「思考过程：」引出了下面的正文。
 * 独立成卡后，它自己是一个完整的小方块，语义上不再和正文粘连。
 */
@Composable
private fun ReasoningBlock(
    reasoning: String,
    iconPack: IconPack,
) {
    val scheme = MaterialTheme.colorScheme
    var expanded by remember { mutableStateOf(false) }
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(AppShapes.inner)
                .background(scheme.surfaceVariant.copy(alpha = 0.28f)),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.ai_reasoning_title),
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = if (expanded) iconPack.actionChevron else iconPack.actionChevronDown,
                contentDescription = null,
                tint = scheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
        }
        if (expanded) {
            PjmDivider(modifier = Modifier.padding(horizontal = 10.dp))
            Text(
                text = reasoning,
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
                modifier =
                    Modifier
                        .heightIn(max = 240.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 9.dp),
            )
        }
    }
}

/**
 * Markdown 正文。
 *
 * 解析**放在后台线程**：CommonMark 的 parse 对 16KB 文档约 0.37ms，
 * 66KB 约 1.6ms（实测）。流式输出时每批 token 都要重解析，
 * 放主线程会掉帧。
 */
@Composable
private fun MarkdownBody(
    text: String,
    onCopyCode: (String) -> Unit = {},
) {
    val blocks by rememberMarkdownBlocks(text)
    MarkdownContent(
        blocks = blocks,
        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
        onCopyCode = onCopyCode,
    )
}

/** 把文本复制到剪贴板并提示 */
@Composable
private fun rememberCopyAction(): (String) -> Unit {
    val context = LocalContext.current
    val copiedMsg = stringResource(R.string.ai_copied)
    return remember(copiedMsg) {
        { content: String ->
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("pjm_ai", content))
            AppNoticeBus.info(title = copiedMsg)
        }
    }
}

/** 「回到底部」按钮 */
@Composable
private fun ScrollToBottomButton(
    iconPack: IconPack,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = AppShapes.pill,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.92f),
        border = androidx.compose.foundation.BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        PjmIconButton(
            icon = iconPack.actionChevronDown,
            contentDescription = stringResource(R.string.chat_scroll_to_bottom),
            onClick = onClick,
        )
    }
}

/**
 * 「模型正在思考」的三点动画（自绘，不引第三方动效库）。
 *
 * 为什么自己画：项目里所有动效都是自绘的（进度条、页面滑入），
 * 混一个第三方动效库进来会带来一整套新的风格与体积。
 */
@Composable
private fun ThinkingBubble() {
    val transition = rememberInfiniteTransition(label = "chat-thinking")
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            modifier = Modifier.widthIn(min = 52.dp),
            shape =
                RoundedCornerShape(
                    topStart = 4.dp,
                    topEnd = 16.dp,
                    bottomEnd = 16.dp,
                    bottomStart = 16.dp,
                ),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
            border = androidx.compose.foundation.BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                repeat(3) { index ->
                    val alpha by transition.animateFloat(
                        initialValue = 0.25f,
                        targetValue = 1f,
                        animationSpec =
                            infiniteRepeatable(
                                // 三个点错开相位：一起呼吸会像整体在闪，不像依次跳动
                                animation = tween(durationMillis = 600, delayMillis = index * 200),
                                repeatMode = RepeatMode.Reverse,
                            ),
                        label = "dot-$index",
                    )
                    Box(
                        modifier =
                            Modifier
                                .size(6.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha)),
                    )
                }
            }
        }
    }
}

/** 出错行：图标 + 原因。失败与「不可用」分开表达（见 ChatViewModel 的注释）。 */
@Composable
private fun ErrorRow(
    error: String,
    iconPack: IconPack,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(AppShapes.inner)
                .background(scheme.errorContainer.copy(alpha = 0.55f))
                .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = iconPack.stateWarning,
            contentDescription = null,
            tint = scheme.error,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = error,
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onErrorContainer,
        )
    }
}

/**
 * 底部输入条。
 *
 * 发送按钮用图标按钮而不是带文字的按钮：聊天页里输入框占满整行，
 * 再加一个「发送」文字按钮会把输入区挤窄。
 *
 * ### 生成中换成「停止」
 * 生成时发送按钮变成停止按钮 —— 用户在等一个可能很长的回答，
 * 必须能打断。取消链路是通的：取消协程会一路传到
 * provider 的 `continuation.invokeOnCancellation`，那里断掉 SSE 连接。
 */
@Composable
private fun ChatInputBar(
    enabled: Boolean,
    busy: Boolean,
    text: String,
    onTextChange: (String) -> Unit,
    iconPack: IconPack,
    onSend: (String) -> Unit,
    onStop: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val canSend = enabled && text.isNotBlank()

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                // 只在这一处加 imePadding：键盘弹起时输入条上移。
                // 消息列表不需要 —— 它在输入条上方，随输入条一起被顶上去。
                .imePadding()
                .padding(horizontal = PjmSpacing.ScreenGutter, vertical = 8.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        OutlinedTextField(
            value = text,
            onValueChange = onTextChange,
            modifier = Modifier.weight(1f),
            placeholder = { Text(stringResource(R.string.chat_input_hint)) },
            enabled = enabled,
            maxLines = 4,
            shape = AppShapes.field,
        )
        Spacer(Modifier.width(8.dp))
        if (busy) {
            PjmIconButton(
                icon = iconPack.actionStop,
                contentDescription = stringResource(R.string.chat_stop),
                onClick = onStop,
            )
        } else {
            PjmIconButton(
                icon = iconPack.actionSend,
                contentDescription = stringResource(R.string.chat_send),
                enabled = canSend,
                onClick = {
                    val payload = text.trim()
                    if (payload.isNotEmpty()) {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onTextChange("")
                        onSend(payload)
                    }
                },
            )
        }
    }
}

/**
 * 会话列表弹窗。
 *
 * 聊天记录明文存在本机，所以「删一个会话」与「清空全部」都属于不可逆操作 ——
 * 「清空全部」必须二次确认，删单个会话只删自己刚点的那个，风险面小。
 */
@Composable
private fun ChatSessionDialog(
    sessions: List<ChatSessionEntity>,
    currentSessionId: String?,
    iconPack: IconPack,
    onOpen: (String) -> Unit,
    onDelete: (String) -> Unit,
    onClearAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    var showClearConfirm by remember { mutableStateOf(false) }

    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.ai_action_sessions),
        confirmButton = {
            TextActionButton(text = stringResource(R.string.ai_cancel), onClick = onDismiss)
        },
        dismissButton = {
            if (sessions.isNotEmpty()) {
                DangerActionButton(
                    text = stringResource(R.string.ai_action_clear_history),
                    onClick = { showClearConfirm = true },
                )
            }
        },
    ) {
        if (sessions.isEmpty()) {
            Text(
                text = stringResource(R.string.ai_no_session),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(sessions, key = { it.id }) { session ->
                    SessionRow(
                        title = session.title,
                        updatedAt = session.updatedAt,
                        active = session.id == currentSessionId,
                        iconPack = iconPack,
                        onClick = {
                            onOpen(session.id)
                            onDismiss()
                        },
                        onDelete = { onDelete(session.id) },
                    )
                }
            }
        }
    }

    // 清空全部：二次确认
    if (showClearConfirm) {
        PjmAeroDialog(
            onDismissRequest = { showClearConfirm = false },
            title = stringResource(R.string.ai_clear_history_confirm_title),
            confirmButton = {
                DangerActionButton(
                    text = stringResource(R.string.ai_clear_history_confirm),
                    onClick = {
                        showClearConfirm = false
                        onClearAll()
                        onDismiss()
                    },
                )
            },
            dismissButton = {
                TextActionButton(
                    text = stringResource(R.string.ai_cancel),
                    onClick = { showClearConfirm = false },
                )
            },
        ) {
            Text(
                text = stringResource(R.string.ai_clear_history_confirm_desc, sessions.size),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

/**
 * 会话列表里的一行：标题 + 时间 + 删除。
 *
 * ### 为什么必须带时间
 * 会话标题取的是第一句话，而用户经常用同一句话开好几个会话
 *（实测就有三个都叫「资源柜里现在有哪些文件？」）——
 * 只显示标题的话，列表上是三行**一模一样**的字，根本不知道自己点哪个。
 * 带上「什么时候聊的」立刻能分辨。
 *
 * ### 为什么删除按钮是灰的、且不占满高
 * 原来用了 `danger = true` 的实心红图标，一行一个，三个红垃圾桶排在列表右侧 ——
 * **比会话标题本身更吸引视线**，看起来像一个删除面板。
 * 删除是低频动作，不该抢标题的位置；留灰、只在按下时有反馈即可。
 */
@Composable
private fun SessionRow(
    title: String,
    updatedAt: Long,
    active: Boolean,
    iconPack: IconPack,
    onClick: () -> Unit,
    onDelete: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(AppShapes.inner)
                .background(if (active) scheme.primaryContainer.copy(alpha = 0.45f) else scheme.surface.copy(alpha = 0.7f))
                .clickable(onClick = onClick)
                .padding(start = 14.dp, end = 4.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                color = if (active) scheme.onPrimaryContainer else scheme.onSurface,
                maxLines = 1,
            )
            Text(
                text = formatSessionTime(updatedAt),
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant.copy(alpha = 0.75f),
            )
        }
        PjmIconButton(
            icon = iconPack.actionDelete,
            contentDescription = stringResource(R.string.action_delete),
            onClick = onDelete,
        )
    }
}

/**
 * 会话时间：今天只给时刻，更早给日期。
 *
 * 不引 `java.time` 的格式化器：这里只需要「今天 / 昨天 / 月-日」三档，
 * 手写比拖一个 Formatter 进来更省，也不会因为系统语言变化出现半中半英。
 */
private fun formatSessionTime(millis: Long): String {
    if (millis <= 0L) return ""
    val now = java.util.Calendar.getInstance()
    val then =
        java.util.Calendar
            .getInstance()
            .apply { timeInMillis = millis }
    val hour = then.get(java.util.Calendar.HOUR_OF_DAY)
    val minute = then.get(java.util.Calendar.MINUTE)
    val hhmm = "%02d:%02d".format(hour, minute)
    if (isSameDay(now, then)) return "今天 $hhmm"
    now.add(java.util.Calendar.DAY_OF_YEAR, -1)
    if (isSameDay(now, then)) return "昨天 $hhmm"
    return "%d-%02d-%02d".format(
        then.get(java.util.Calendar.YEAR),
        then.get(java.util.Calendar.MONTH) + 1,
        then.get(java.util.Calendar.DAY_OF_MONTH),
    )
}

/** 两个时刻是否落在同一天 */
private fun isSameDay(
    a: java.util.Calendar,
    b: java.util.Calendar,
): Boolean =
    a.get(java.util.Calendar.YEAR) == b.get(java.util.Calendar.YEAR) &&
        a.get(java.util.Calendar.DAY_OF_YEAR) == b.get(java.util.Calendar.DAY_OF_YEAR)
