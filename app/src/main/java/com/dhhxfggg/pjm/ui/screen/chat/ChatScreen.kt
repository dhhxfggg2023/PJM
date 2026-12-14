package com.dhhxfggg.pjm.ui.screen.chat

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.AiTokenUsage
import com.dhhxfggg.pjm.domain.ai.ChatAttachment
import com.dhhxfggg.pjm.domain.ai.OutgoingAttachment
import com.dhhxfggg.pjm.domain.ai.memory.MemoryEntry
import com.dhhxfggg.pjm.domain.ai.mood.MoodState
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmEmptyState
import com.dhhxfggg.pjm.ui.component.PjmIconButton
import com.dhhxfggg.pjm.ui.component.PjmTextField
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.theme.IconPack
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.rememberIconPack
import com.dhhxfggg.pjm.ui.viewmodel.AttachmentUi
import com.dhhxfggg.pjm.ui.viewmodel.ChatViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 「记住这条」的编辑弹窗。
 *
 * 草稿**预填**这条回答的开头，但用户可以改：记忆是索引不是原文，
 * 存的应该是「他认可的那一句」而不是「模型说的前 160 个字」。
 */
@Composable
private fun RememberDialog(
    initial: String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember(initial) { mutableStateOf(initial) }
    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.chat_remember_title),
        confirmButton = {
            PrimaryActionButton(
                text = stringResource(R.string.chat_remember_save),
                enabled = text.isNotBlank(),
                onClick = { onSave(text) },
            )
        },
        dismissButton = {
            TextActionButton(text = stringResource(R.string.action_cancel), onClick = onDismiss)
        },
    ) {
        Column {
            Text(
                text = stringResource(R.string.chat_remember_desc, MemoryEntry.MAX_TEXT_CHARS),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = PjmSpacing.Small),
            )
            PjmTextField(
                value = text,
                onValueChange = { text = it.take(MemoryEntry.MAX_TEXT_CHARS) },
                label = stringResource(R.string.chat_remember_label),
                placeholder = null,
                singleLine = false,
                minLines = 3,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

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
    // 待批准的请求：闸门裁决成「要问一次」时，工具执行正挂起在这里等用户
    val pendingApproval by viewModel.pendingApproval.collectAsStateWithLifecycle()
    val iconPack = rememberIconPack()
    val listState = rememberLazyListState()
    var showSessionList by remember { mutableStateOf(false) }
    var showPersonaPicker by remember { mutableStateOf(false) }
    var showMoodDialog by remember { mutableStateOf(false) }

    // 判断有 45 分钟 TTL；到点把 chip 一起收掉。
    // 只靠发送时过滤的话，用户不发言就会一直看到一个已经失效的判断。
    LaunchedEffect(state.detectedMood?.createdAt) {
        val mood = state.detectedMood ?: return@LaunchedEffect
        val remaining = mood.createdAt + MoodState.TTL_MS - System.currentTimeMillis()
        if (remaining > 0) delay(remaining)
        viewModel.clearMood()
    }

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

    // 停止生成时把排着的插话还回输入框。
    //
    // 插话时输入框被清空、内容进了待发队列；用户若随即点「停止」，
    // 那条内容会被丢掉，用户看不到任何提示 —— 「输入了、点了发送、什么都没发生」。
    // 还原回输入框，内容就还在，由用户决定要不要再发。
    val restoredDraft = state.restoredDraft
    LaunchedEffect(restoredDraft) {
        val draft = restoredDraft ?: return@LaunchedEffect
        inputText = draft
        viewModel.consumeRestoredDraft()
    }

    // 待发送的附件。字节**不在这里读**（见 ChatPendingAttachments 的说明）：
    // 选完立刻读进内存会让几十 MB 常驻，而用户可能选完又删掉几张。
    var pending by remember { mutableStateOf<List<PendingAttachment>>(emptyList()) }
    // 附件来源面板 / 资源柜挑选弹窗的开合
    var attachmentMenuOpen by remember { mutableStateOf(false) }
    var cabinetPickerOpen by remember { mutableStateOf(false) }
    // 正在读附件：读期间挡住第二次发送，避免同一批附件发两遍
    var readingAttachment by remember { mutableStateOf(false) }
    // 点开查看的附件；null = 没有
    var viewerItem by remember { mutableStateOf<AttachmentUi?>(null) }
    // 打开面板时要把键盘收起来：两者都从底部展开，会互相顶。
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val context = LocalContext.current
    // 读附件 + 发请求都要挂协程，但触发点在输入条（Composable 的深层），
    // 作用域必须提到这一层 —— 放在 if 分支里只会是那个分支的局部变量。
    val scope = rememberCoroutineScope()
    val readFailedMsg = stringResource(R.string.chat_attachment_read_failed)
    val tooLargeMsg = stringResource(R.string.chat_attachment_too_large)
    val unsupportedMsg = stringResource(R.string.chat_attachment_unsupported)
    // 气泡里的音频播放器：整页一个，滚动不丢状态（见 ChatAudioController）
    val audio = remember(scope) { ChatAudioController(context.applicationContext, scope) }
    DisposableEffect(audio) { onDispose { audio.release() } }

    // 相册只给图片：图片是模型**真的能看**的东西。
    // 视频/音频不从这里走 —— 它们本来就该在资源柜里，从库里发只记引用、零复制。
    val albumPicker =
        rememberLauncherForActivityResult(
            ActivityResultContracts.PickMultipleVisualMedia(MAX_ALBUM_PICKS),
        ) { uris ->
            if (uris.isEmpty()) return@rememberLauncherForActivityResult
            scope.launch {
                val added =
                    uris.mapNotNull { uri ->
                        val meta = readPickedFileMeta(context, uri) ?: return@mapNotNull null
                        PendingAttachment(
                            key = nextPendingKey(),
                            name = meta.first,
                            kind = ChatAttachment.Kind.of(meta.first, meta.third),
                            size = meta.second,
                            mime = meta.third,
                            uri = uri,
                        )
                    }
                pending = pending + added
            }
        }

    // 系统文件选择器：只要「AI 真能读」的类型。
    // 过滤在这里做第一道（不让人选到根本发不出去的东西），
    // 选中之后还有第二道校验（有些选择器会无视 MIME 过滤）。
    val filePicker =
        rememberLauncherForActivityResult(
            ActivityResultContracts.OpenMultipleDocuments(),
        ) { uris ->
            if (uris.isEmpty()) return@rememberLauncherForActivityResult
            scope.launch {
                val accepted = mutableListOf<PendingAttachment>()
                var rejected = 0
                var tooLarge = 0
                uris.forEach { uri ->
                    val meta = readPickedFileMeta(context, uri) ?: return@forEach
                    val (name, size, mime) = meta
                    val kind = ChatAttachment.Kind.of(name, mime)
                    val readable =
                        kind == ChatAttachment.Kind.Image ||
                            FileUtils.isPdfFile(name) ||
                            FileUtils.isTextFile(name) ||
                            mime?.let { it.startsWith("text/") || it == "application/json" } == true
                    when {
                        !readable -> rejected++
                        size > MAX_LOCAL_ATTACHMENT_BYTES -> tooLarge++
                        else ->
                            accepted.add(
                                PendingAttachment(
                                    key = nextPendingKey(),
                                    name = name,
                                    kind = kind,
                                    size = size,
                                    mime = mime,
                                    uri = uri,
                                ),
                            )
                    }
                }
                if (rejected > 0) AppNoticeBus.warning(title = unsupportedMsg)
                if (tooLarge > 0) AppNoticeBus.warning(title = tooLargeMsg)
                pending = pending + accepted
            }
        }

    // 当前模型能不能看图：服务端声明了不支持才隐藏入口。
    // 没声明（null）时**照常显示** —— 大多数官方 /models 什么都不声明，
    // 一律隐藏会把所有模型都变成「不支持看图」。
    val supportsVision = state.supportsVision != false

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
    //
    // 流式那一段的 key 必须用**长度**而不是「有没有内容」：
    // 用布尔值时，从「有字」到「更多字」不改变 key，effect 不会重跑，
    // 长回答生成到一半就停住不再跟到底。
    LaunchedEffect(state.messages.size, streaming.length, state.isBusy, state.error) {
        if (state.messages.isNotEmpty() && atBottom) {
            val lastIndex =
                listState.layoutInfo.totalItemsCount - 1
            if (lastIndex >= 0) {
                listState.animateScrollToItem(lastIndex)
            }
        }
    }

    // 本会话累计用量：把各条消息落库的 token 加起来。
    //
    // 只依赖 [state.messages] —— 消息列表是唯一的真相来源，切会话、重启后都还在，
    // 不像「实时用量」那样只对最后一条有效。用 remember 缓存，避免每次重组都重算。
    val sessionUsage =
        remember(state.messages) {
            state.messages.fold(AiTokenUsage.NONE) { acc, msg ->
                val u = msg.toTokenUsage() ?: return@fold acc
                acc + u
            }
        }

    // 键盘这一段只在这里补一次。
    //
    // 边到边之后窗口不再被键盘顶小（`adjustResize` 在 edge-to-edge 下不收缩窗口），
    // 键盘占的高度只能靠 ime 的 inset 让出来。而 ime 的 inset 是从屏幕底沿算起的，
    // 已经把系统导航条那段算在内 —— 所以不能让底栏留白和键盘高度相加，
    // 否则同一段高度被补两遍，输入框和键盘之间会多出一条白带。
    //
    // ### 为什么不是 `if (imeVisible) 0.dp else bottomPadding`
    // `WindowInsets.isImeVisible` 在整个收起动画期间一直是 true，动画**结束**才翻成 false；
    // 而 ime 的 inset 是跟着动画连续变小的。那版的效果就是：输入框先跟着键盘一路滑到
    // 屏幕最底下（这时底栏留白仍是 0），最后一帧 bottomPadding 才补上、把它抬起一截 ——
    // 真机上看到的就是「键盘下降，输入框下降很多然后回弹」。
    //
    // 现在把两者取大者，并且在**布局阶段**求值（不读进组合：键盘动画每帧都不会触发重组）。
    // 键盘高时听键盘的，键盘收起后自然落在底栏留白上，中间没有任何一帧会陷下去。
    //
    // 底栏高度只在它**在场**时才是真值：键盘弹起后底栏被撤掉（见 Navigation 的
    // showBottomBar），Scaffold 给的 bottomPadding 会掉到导航条高度；跟着它走
    // 同样会在最后一帧把输入框抬起来，所以记住它显示时的最大值。
    val imeVisible = WindowInsets.isImeVisible
    var bottomBarInset by remember { mutableStateOf(0.dp) }
    if (!imeVisible && bottomPadding > bottomBarInset) bottomBarInset = bottomPadding
    val restingBottom = maxOf(bottomBarInset, bottomPadding)
    val restingInset = remember(restingBottom) { WindowInsets(bottom = restingBottom) }

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.ime.union(restingInset)),
    ) {
        ChatTopBar(
            iconPack = iconPack,
            modelLabel = state.modelLabel,
            providerLabel = state.providerLabel,
            personaLabel = state.personaLabel,
            moodLabel = state.detectedMood?.label,
            onNewSession = viewModel::newSession,
            onOpenSessions = { showSessionList = true },
            onOpenPersonas = { showPersonaPicker = true },
            onOpenMood = { showMoodDialog = true },
            canSwitchPersona = state.personaBook.personas.size > 1,
        )
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when {
                // 未配置 AI 服务：给明确出口，而不是让人对着禁用输入框发呆
                !state.configured ->
                    Box(modifier = Modifier.fillMaxSize().padding(horizontal = PjmSpacing.Large), contentAlignment = Alignment.Center) {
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
                    Box(modifier = Modifier.fillMaxSize().padding(horizontal = PjmSpacing.Large), contentAlignment = Alignment.Center) {
                        PjmEmptyState(
                            icon = iconPack.stateWarning,
                            title = stringResource(R.string.chat_unavailable_title),
                            description = state.unavailable,
                            actionLabel = stringResource(R.string.chat_go_settings),
                            actionIcon = iconPack.settings,
                            onAction = onOpenSettings,
                        )
                    }

                // 已配置但还没有对话：什么都不画。
                // 原来这里铺「示例问题 + 引导文案」，用户明确说过不要教他怎么问。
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
                        // 只有**最后一条回答**能重新生成：服务层把「重新生成」实现成
                        // 「删掉这条及其之后、再插新答案」，对中间某条点它会把后面
                        // 十几轮对话整段删掉。服务层还有一道硬闸门，这里是第一道。
                        val lastAssistantId =
                            remember(state.messages) {
                                state.messages.lastOrNull { it.role == ChatViewModel.ROLE_ASSISTANT }?.id
                            }
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize().padding(horizontal = PjmSpacing.ScreenGutter),
                            // 底部留白随「回到底部」按钮出现与否变化：
                            // 那个按钮是浮在列表上的圆形浮层，消息气泡是整行宽的 ——
                            // 不留白时它正好压在最后一条回答的右边缘文字上。
                            contentPadding =
                                PaddingValues(
                                    top = 12.dp,
                                    bottom = if (!atBottom && !imeVisible) 64.dp else 12.dp,
                                ),
                            verticalArrangement = Arrangement.spacedBy(PjmSpacing.Compact),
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
                                            hideReasoning = item.hideReasoning,
                                            onRegenerate = if (item.message.id == lastAssistantId) viewModel::regenerate else null,
                                            // 记忆关着时传 null：按钮根本不该出现
                                            onRemember = if (state.memoryEnabled) ({ text -> viewModel.offerRemember(text) }) else null,
                                            onCopyCode = copyCode,
                                            onLoadImage = viewModel::imageOf,
                                            attachments = state.attachments[item.message.id].orEmpty(),
                                            audio = audio,
                                            onOpenAttachment = { viewerItem = it },
                                        )

                                    is ChatDisplayItem.RoundProcess ->
                                        RoundProcessBlock(
                                            item = item,
                                            iconPack = iconPack,
                                        )
                                }
                            }
                            if (streaming.isNotEmpty()) {
                                item(key = "streaming", contentType = "streaming") {
                                    StreamingBubble(text = streaming, iconPack = iconPack, onCopyCode = copyCode)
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
                            // 补充说明：不是错误，不画红色错误卡 ——
                            // 「只想到一半」「工具轮次用尽」都不是失败，用中性提示行区分。
                            state.endNote?.let { note ->
                                item(key = "end_note", contentType = "end_note") {
                                    EndNoteRow(note = note)
                                }
                            }
                            // 待批准的提议卡：闸门裁决成「要问一次」时出现在这里。
                            // 工具执行在等用户的决定，所以这张卡必须显眼。
                            pendingApproval?.takeIf { request -> request.sessionId == state.sessionId }?.let { request ->
                                item(key = "approval", contentType = "approval") {
                                    ApprovalCard(
                                        request = request,
                                        onApprove = { viewModel.respondToApproval(true) },
                                        onApproveForSession = { viewModel.respondToApproval(true, rememberForSession = true) },
                                        onReject = { viewModel.respondToApproval(false) },
                                    )
                                }
                            }
                        }

                        // 「回到底部」：用户往上翻了才出现。
                        //
                        // 位置必须是**右下角**而不是居中：居中时它正好压在某条回答的正文上
                        // （实机看到的是「展开」两个字被一个半透明圆盖住），
                        // 而右下角是空白概率最高、拇指也最容易够到的地方。
                        // 键盘弹起时不显示：那时视野本来就小，浮层只会挡字。
                        if (!atBottom && !imeVisible) {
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
                                modifier = Modifier.align(Alignment.BottomEnd).padding(end = PjmSpacing.ScreenGutter, bottom = PjmSpacing.Normal),
                            )
                        }
                    }
            }
        }

        // 「记住这条」：先给一份可编辑的草稿，用户确认后写进长期记忆。
        // 不做成「点一下直接存」：一条记忆上限 160 字，直接截断多半会存成半句话。
        state.memoryDraft?.let { draft ->
            RememberDialog(
                initial = draft,
                onSave = viewModel::saveRemember,
                onDismiss = viewModel::cancelRemember,
            )
        }

        // 未配置服务时不摆输入框。
        //
        // 摆着的话它会渲染成「灰框 + 可点的样子」：用户点一下没有任何反应，
        // 也分不清是没配置还是输入框坏了。上方已经给出「去设置」的明确出口，
        // 底部再放一个不可用的控件只会制造第二个疑问。
        if (state.configured) {
            // 发送（普通/插话共用）：发的时候才把附件读成字节 ——
            // 选完立刻读会让几十 MB 常驻，而用户可能选完又删掉几张。
            // 读期间先占住入口，避免连点把同一批附件发两遍。
            fun doSend(payload: String) {
                if (readingAttachment) return

                // 草稿只在**确认要发**的那一刻清空。
                // 之前清空动作在输入框里（点发送就先清），而附件可能一张都读不出来、
                // 消息根本没发出去 —— 用户打了半天的字凭空消失，连失败提示都可能没有。
                fun dispatch(outgoing: List<OutgoingAttachment>) {
                    // 只清掉「这次发出去的那段草稿」：读附件期间用户可能又输入了新内容，
                    // 那部分不属于这次发送，不能跟着一起消失。
                    if (inputText.trim() == payload) inputText = ""
                    pending = emptyList()
                    viewModel.send(payload, outgoing)
                }
                val snapshot = pending
                if (snapshot.isEmpty()) {
                    dispatch(emptyList())
                    return
                }
                readingAttachment = true
                scope.launch {
                    try {
                        val (outgoing, failed) = resolvePending(context, snapshot)
                        if (failed > 0) AppNoticeBus.warning(title = readFailedMsg)
                        // 一个都没读出来：**什么都不动** —— 草稿与待发送附件原样留着，
                        // 用户补个能读的附件再点一次就行。
                        if (outgoing.isEmpty()) return@launch
                        dispatch(outgoing)
                    } finally {
                        readingAttachment = false
                    }
                }
            }

            // 待发送附件排在输入卡上方：先看到「要发什么」，再看到输入框
            PendingAttachmentStrip(
                items = pending,
                iconPack = iconPack,
                onRemove = { item -> pending = pending.filterNot { it.key == item.key } },
                modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter),
            )

            // 附件面板贴在输入卡正上方：从卡片里展开，而不是另开一层浮层。
            // 键盘先收起来 —— 面板与键盘同时出现时，两者的高度会把输入卡夹在中间。
            ChatAttachmentPanel(
                visible = attachmentMenuOpen,
                iconPack = iconPack,
                onPickAlbum = {
                    attachmentMenuOpen = false
                    albumPicker.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                    )
                },
                onPickFile = {
                    attachmentMenuOpen = false
                    filePicker.launch(AI_READABLE_MIME_TYPES)
                },
                onPickCabinet = {
                    attachmentMenuOpen = false
                    cabinetPickerOpen = true
                },
                modifier = Modifier.padding(horizontal = PjmSpacing.ScreenGutter),
            )

            ChatInputBar(
                // 生成中也允许输入（插话）：输入框常开，busy 只切换按钮区形态。
                enabled = true,
                busy = state.isBusy,
                text = inputText,
                onTextChange = { inputText = it },
                iconPack = iconPack,
                // 生成中这条走插话：取消当前生成、立即回答新输入的这条（带附件也支持）。
                onSendInterrupt = ::doSend,
                onSend = ::doSend,
                onStop = viewModel::stop,
                onPickAttachment = {
                    // 开关面板，而不是打开系统菜单；顺手收起键盘，
                    // 否则面板和键盘一起把消息区挤成一条缝。
                    attachmentMenuOpen = !attachmentMenuOpen
                    if (attachmentMenuOpen) {
                        keyboard?.hide()
                        focusManager.clearFocus()
                    }
                },
                attachmentPanelOpen = attachmentMenuOpen,
            )

            // 统计行：键盘弹起时**不显示** —— 它只是常驻读数，
            // 而键盘上方每一 dp 都该留给对话与输入，多一行字会把输入卡顶得发飘。
            AnimatedVisibility(visible = !imeVisible, enter = fadeIn(), exit = fadeOut()) {
                ChatUsageFooter(
                    contextWindow = state.contextWindow,
                    lastUsage = state.lastUsage,
                    lastRounds = state.lastRounds,
                    totalUsage = sessionUsage,
                )
            }
        }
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

    if (showMoodDialog) {
        state.detectedMood?.let { mood ->
            MoodDialog(
                state = mood,
                onClear = {
                    viewModel.clearMood()
                    showMoodDialog = false
                },
                onDismiss = { showMoodDialog = false },
            )
        }
    }

    if (cabinetPickerOpen) {
        CabinetAttachmentPicker(
            iconPack = iconPack,
            onDismiss = { cabinetPickerOpen = false },
            onConfirm = { entities ->
                cabinetPickerOpen = false
                // 库里的文件只记引用：不复制、不转码、不占额外空间。
                // 名字与大小取库里那份 —— 之后即使在库里改名，气泡里显示的还是发送时的名字。
                pending =
                    pending +
                    entities.map { entity ->
                        PendingAttachment(
                            key = nextPendingKey(),
                            name = FileUtils.normalizedDisplayName(entity),
                            kind = ChatAttachment.Kind.of(entity.name, null),
                            size = entity.size,
                            cabinetEntity = entity,
                        )
                    }
            },
        )
    }

    viewerItem?.let { item ->
        AttachmentViewerDialog(item = item, onDismiss = { viewerItem = null })
    }
}

/**
 * 相册一次最多选几张。
 *
 * 不是随便定的：图片是要 base64 进请求的，一张缩完几十到一两百 KB，
 * 十几张就能把请求体顶到服务端上限，而模型一次也看不过来那么多张。
 * 超过这个数用户应该分批发。
 */
private const val MAX_ALBUM_PICKS = 9

/**
 * 系统文件选择器只显示「AI 真能读」的类型。
 *
 * 过滤放在选择器这一层，是为了让用户**选不到**发不出去的东西；
 * 选中之后还有第二道校验（有些机型的选择器会无视 MIME 过滤）。
 * 这里只列图片、PDF、文本三类 —— Word/PPT/压缩包目前没有解析路径，
 * 列出来只会让用户选中之后收到一句「读不了」。
 */
private val AI_READABLE_MIME_TYPES =
    arrayOf("image/*", "application/pdf", "text/*", "application/json", "application/xml")

/** 待发送附件的本地唯一键（同一份文件可以被选两次，键不能按名字生成） */
private fun nextPendingKey(): Long = PENDING_KEY_SEQUENCE.incrementAndGet()

private val PENDING_KEY_SEQUENCE =
    java.util.concurrent.atomic
        .AtomicLong(0)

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
internal fun ChatTopBar(
    iconPack: IconPack,
    modelLabel: String,
    providerLabel: String,
    personaLabel: String,
    moodLabel: String?,
    onNewSession: () -> Unit,
    onOpenSessions: () -> Unit,
    onOpenPersonas: () -> Unit,
    onOpenMood: () -> Unit,
    canSwitchPersona: Boolean,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                // 状态栏高度必须让出来：ChatScreen 自己不画 Scaffold，
                // 没有这行标题就会画到状态栏底下，被时间和电量图标压住
                // （「聊天」两个字会和状态栏的时间叠在一起）。
                .statusBarsPadding()
                .padding(start = PjmSpacing.ScreenGutter, end = PjmSpacing.Small, top = PjmSpacing.Tight, bottom = PjmSpacing.Tight),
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
        // 心情放在人格左边：它描述的是「用户此刻」，比「用哪份人格」更靠前。
        // 没有判断时不占位 —— 空标签会让用户以为它一直在盯着自己。
        moodLabel?.let { label ->
            MoodChip(label = label, onClick = onOpenMood)
            Spacer(Modifier.width(PjmSpacing.Hair))
        }
        // 人格 chip：点开切换。
        // 用 chip 而不是再放一个图标按钮 —— 顶栏右侧已经有两个图标，
        // 第三个会挤成一条；而人格是「当前状态」，与那两个「动作」不是一类东西。
        //
        // 名字为空时显示「未命名」而**不是隐藏整块**：人格没起名是很常见的情形
        // （直接写风格就开始用），隐藏掉等于用户切了人格却看不到任何痕迹。
        //
        // 库里只有一份人格时不可点：那时候「切换」没有任何选项，
        // 点开只会看到两行同一个名字（用户会以为有两份人格）。
        PersonaChip(
            label = personaLabel.ifBlank { stringResource(R.string.ai_personas_untitled) },
            iconPack = iconPack,
            onClick = if (canSwitchPersona) onOpenPersonas else null,
        )
        Spacer(Modifier.width(PjmSpacing.Hair))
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
