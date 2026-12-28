package com.dhhxfggg.pjm.ui.screen.chat

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.contextmenu.modifier.filterTextContextMenuComponents
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.model.ChatMessageEntity
import com.dhhxfggg.pjm.domain.ai.AiTokenUsage
import com.dhhxfggg.pjm.domain.ai.StoredAnswerText
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.ui.component.MarkdownContent
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmDivider
import com.dhhxfggg.pjm.ui.component.PjmIconButton
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.component.buildSensitiveClipData
import com.dhhxfggg.pjm.ui.screen.rememberMarkdownBlocks
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.IconPack
import com.dhhxfggg.pjm.ui.theme.PjmIconSize
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.theme.PjmStroke
import com.dhhxfggg.pjm.ui.theme.chatSp
import com.dhhxfggg.pjm.ui.viewmodel.AttachmentUi
import com.dhhxfggg.pjm.ui.viewmodel.ChatViewModel

/**
 * 用户气泡的正文样式。
 *
 * 15sp / 24sp（乘用户设置的字号倍数）：比模型回答（16sp / 27sp）小一档 ——
 * 用户说的话通常是一两句，不需要长段阅读的行高；比 14sp 大是因为它同样是
 * 「内容」，不是说明文字。
 */
@Composable
private fun userBodyStyle() =
    androidx.compose.ui.text.TextStyle(
        fontSize = chatSp(15f),
        lineHeight = chatSp(24f),
    )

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
internal fun MessageBubble(
    message: ChatMessageEntity,
    iconPack: IconPack,
    /** 思考过程已被收进整轮摘要，气泡里不再重复显示 */
    hideReasoning: Boolean = false,
    /**
     * 重新生成这条回答；null = 这条不可重新生成。
     *
     * 只有**最后一条**回答可重新生成 —— 服务层的语义是「替换到末尾」，
     * 见 `ChatService.regenerate` 里的解释。
     */
    onRegenerate: ((Long) -> Unit)? = null,
    onCopyCode: (String) -> Unit = {},
    /** 按文件名读一张聊天附图的字节；库里只存文件名，字节要按需读 */
    onLoadImage: suspend (String) -> ByteArray? = { null },
    /** 这条消息带的附件（已解析好：库内文件实体 / 本地文件都在里面） */
    attachments: List<AttachmentUi> = emptyList(),
    /** 气泡内音频播放器（整页一个，见 ChatAudioController） */
    audio: ChatAudioController? = null,
    /** 点开一个附件（全屏查看/播放） */
    onOpenAttachment: (AttachmentUi) -> Unit = {},
    /** 「记住这条」；null = 不显示（记忆总开关关着时） */
    onRemember: ((String) -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    when (message.role) {
        ChatViewModel.ROLE_USER ->
            Box(modifier = Modifier.fillMaxWidth()) {
                Surface(
                    modifier = Modifier.align(Alignment.TopEnd).widthIn(max = 300.dp),
                    shape =
                        RoundedCornerShape(
                            topStart = AppShapes.bubble,
                            topEnd = AppShapes.bubbleTail,
                            bottomEnd = AppShapes.bubble,
                            bottomStart = AppShapes.bubble,
                        ),
                    color = scheme.primaryContainer,
                ) {
                    Column {
                        // 附件在上、文字在下：用户发图时那句话往往只是「这是什么」，
                        // 图才是主体。反过来读起来像「先解释一句，再附图」。
                        if (attachments.isNotEmpty() && audio != null) {
                            MessageAttachments(
                                attachments = attachments,
                                audio = audio,
                                iconPack = iconPack,
                                onOpen = onOpenAttachment,
                                onOpenPlayer = onOpenAttachment,
                            )
                        }
                        // v27 之前的历史消息只有 imagePath、没有附件行 —— 迁移已经把
                        // 它们转成了附件，这一支只为「迁移之后才产生、但没走附件」的
                        // 极端数据兜底：不画的话那张图会永远看不到。
                        if (attachments.isEmpty()) {
                            message.imagePath?.let { name ->
                                val bytes by produceState<ByteArray?>(initialValue = null, name) {
                                    value = onLoadImage(name)
                                }
                                bytes?.let {
                                    AsyncImage(
                                        model = it,
                                        contentDescription = stringResource(R.string.chat_image_sent),
                                        contentScale = ContentScale.Crop,
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .heightIn(max = 220.dp)
                                                .clip(AppShapes.inner),
                                    )
                                }
                            }
                        }
                        if (message.content.isNotBlank()) {
                            SelectionContainer {
                                Text(
                                    text = message.content,
                                    style = userBodyStyle(),
                                    color = scheme.onPrimaryContainer,
                                    modifier =
                                        Modifier
                                            .padding(horizontal = PjmSpacing.CardPadding, vertical = PjmSpacing.CardGap)
                                            .noProcessTextMenu(),
                                )
                            }
                        }
                    }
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
                // 几千像素之外（用户只看到一片滚动日志）。
                //
                // 而且这些内容用户**不需要读**：他要的是模型的结论。
                // 所以默认收起，想看原始数据再点开。
                var expanded by rememberSaveable(message.id) { mutableStateOf(false) }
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
                                .padding(horizontal = PjmSpacing.CardGap, vertical = PjmSpacing.Small),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = if (expanded) iconPack.actionChevronDown else iconPack.actionChevron,
                            contentDescription = null,
                            tint = scheme.onSurfaceVariant.copy(alpha = 0.6f),
                            modifier = Modifier.size(PjmIconSize.Inline),
                        )
                        Spacer(Modifier.width(PjmSpacing.Tight))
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
                    Spacer(Modifier.height(PjmSpacing.Hair))
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = AppShapes.inner,
                        color = scheme.surface.copy(alpha = 0.82f),
                        border = androidx.compose.foundation.BorderStroke(PjmStroke.Hairline, scheme.outlineVariant),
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
                                    .padding(horizontal = PjmSpacing.CardPadding, vertical = PjmSpacing.Small),
                        )
                    }
                }
            }

        else ->
            Column(modifier = Modifier.fillMaxWidth()) {
                // 落库正文保持规范串，仅渲染时替换占位/截断标记并解析思考标签；资源串进 remember 键，切换语言重算
                val noAnswerLabel = stringResource(R.string.chat_stored_answer_no_answer)
                val truncatedLabel = stringResource(R.string.chat_stored_answer_truncated_mark)
                val parsed =
                    remember(message.content, message.reasoning, noAnswerLabel, truncatedLabel) {
                        val shown = StoredAnswerText.localized(message.content, noAnswerLabel, truncatedLabel)
                        if (!message.reasoning.isNullOrBlank()) ParsedContent(message.reasoning, shown) else parseThinkTags(shown)
                    }

                parsed.reasoning?.takeIf { it.isNotBlank() && !hideReasoning }?.let { reasoning ->
                    ReasoningBlock(reasoning = reasoning, iconPack = iconPack)
                    Spacer(Modifier.height(PjmSpacing.Tight))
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
                    border = androidx.compose.foundation.BorderStroke(PjmStroke.Hairline, scheme.outlineVariant),
                ) {
                    Column {
                        // 正文可选中：长按弹出系统的「选择/全选/复制」菜单，
                        // 用户能像在别的应用里一样只复制回答的一段，而不是整条。
                        // 代码块自己有复制按钮，SelectionContainer 与它不冲突。
                        SelectionContainer(modifier = Modifier.noProcessTextMenu()) {
                            MarkdownBody(text = parsed.body, onCopyCode = onCopyCode)
                        }
                        // AI 发给用户的文件（库内引用或它自己生成的文件）。
                        // 放在正文下方、动作行上方：它属于这条回答的内容，
                        // 而不是「这条消息的操作」。
                        if (attachments.isNotEmpty() && audio != null) {
                            MessageAttachments(
                                attachments = attachments,
                                audio = audio,
                                iconPack = iconPack,
                                onOpen = onOpenAttachment,
                                onOpenPlayer = onOpenAttachment,
                            )
                        }
                        MessageActions(
                            content = parsed.body,
                            iconPack = iconPack,
                            onRegenerate = onRegenerate?.let { regenerate -> { regenerate(message.id) } },
                            onRemember = onRemember,
                        )
                    }
                }
            }
    }
}

/** 拆分出的思考过程与正文 */
internal data class ParsedContent(
    val reasoning: String?,
    val body: String,
)

/** 从正文中解析 <think>...</think> 标签 */
internal fun parseThinkTags(content: String): ParsedContent {
    if (!content.contains("<think>")) return ParsedContent(null, content)
    val start = content.indexOf("<think>")
    val end = content.indexOf("</think>")
    return if (end > start) {
        val reasoning = content.substring(start + 7, end).trim()
        val body = (content.substring(0, start) + content.substring(end + 8)).trim()
        ParsedContent(reasoning, body)
    } else {
        val reasoning = content.substring(start + 7).trim()
        val body = content.substring(0, start).trim()
        ParsedContent(reasoning, body)
    }
}

/**
 * 从长按选词的菜单里去掉系统「处理文本」那一组（朗读、翻译、搜索…）。
 *
 * ### 为什么不要它
 * 「处理文本」（`Intent.ACTION_PROCESS_TEXT`）是**其它应用**注册进菜单的入口：
 * 系统装了语音朗读引擎，菜单里就多出一条「朗读」。它是外部应用塞进来的，
 * 和「复制一段话」不是一回事 —— 聊天记录里选中一句话，用户要的就是复制，
 * 多出来的朗读/搜索/翻译只会把菜单撑长、把真正的两个动作挤到边上。
 *
 * ### 为什么按类别整组去掉，而不是只挑「朗读」
 * 菜单项的文案由**外部应用**决定，中文是「朗读」，英文是「Read aloud」，
 * 换个朗读引擎又是另一个词 —— 按文案匹配永远漏。
 * 按 `ProcessTextKey` 这个类别过滤才是稳定判据：这一组整体不带进菜单。
 */
private fun Modifier.noProcessTextMenu(): Modifier =
    filterTextContextMenuComponents { component ->
        component.key !is androidx.compose.foundation.text.contextmenu.data.ProcessTextKey
    }

/**
 * 从落库的消息里取 token 用量。
 *
 * 全 0 视为「没有统计」（老消息、或服务端没给 usage），返回 null 让界面不显示 ——
 * 「消耗了 0 个 token」和「不知道消耗了多少」是两件事，不能混。
 */
internal fun ChatMessageEntity.toTokenUsage(): AiTokenUsage? {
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
 * ### 为什么不在这里显示 token 用量
 * 用量是**整个会话的累计指标**，不是某一条消息的属性。挂在每条回答下面时，
 * 一屏里会出现好几组互相独立的数字，用户反而看不出「这次对话一共花了多少」。
 * 它现在统一放在输入框下方的常驻状态行（见 `ChatComposers.kt` 的 `ChatUsageFooter`），
 * 那里所有数字都只有一份，且随时可见。
 */
@Composable
internal fun MessageActions(
    content: String,
    iconPack: IconPack,
    onRegenerate: (() -> Unit)? = null,
    /**
     * 「记住这条」：把这段内容记进长期记忆。null = 不显示（例如记忆总开关关着）。
     *
     * 传的是**内容**而不是消息 id：这一行本来就拿着正文（复制按钮在用），
     * 再让上层按 id 回查一次库里那张表是多余的往返。
     */
    onRemember: ((String) -> Unit)? = null,
) {
    val copy = rememberCopyAction()
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = PjmSpacing.CardGap, end = PjmSpacing.Tight, bottom = PjmSpacing.Hair),
        horizontalArrangement = Arrangement.spacedBy(PjmSpacing.Hair),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PjmIconButton(
            icon = iconPack.actionCopy,
            contentDescription = stringResource(R.string.ai_action_copy),
            onClick = { copy(content) },
        )
        if (onRemember != null) {
            PjmIconButton(
                icon = iconPack.actionBookmark,
                contentDescription = stringResource(R.string.ai_action_remember),
                onClick = { onRemember(content) },
            )
        }
        if (onRegenerate != null) {
            PjmIconButton(
                icon = iconPack.actionRotate,
                contentDescription = stringResource(R.string.ai_action_regenerate),
                onClick = onRegenerate,
            )
        }
    }
}

/**
 * 正在流式生成的模型消息。
 *
 * 与已完成的模型消息**同一个渲染路径**（[MarkdownBody]）——
 * 否则会出现「生成完的那一刻版式突变」，用户会以为出了什么错。
 */
@Composable
internal fun StreamingBubble(
    text: String,
    iconPack: IconPack,
    onCopyCode: (String) -> Unit = {},
) {
    val scheme = MaterialTheme.colorScheme
    // 与落库消息走同一套 <think> 拆分：否则流式期间思考段混在正文里，
    // 生成完的那一刻突然抽成折叠卡片，用户看到的是一次明显的版式跳动。
    val parsed = remember(text) { parseThinkTags(text) }
    Box(modifier = Modifier.fillMaxWidth()) {
        Column {
            parsed.reasoning?.takeIf { it.isNotBlank() }?.let { reasoning ->
                ReasoningBlock(reasoning = reasoning, iconPack = iconPack)
                Spacer(Modifier.height(PjmSpacing.Tight))
            }
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape =
                    RoundedCornerShape(
                        topStart = AppShapes.bubbleTail,
                        topEnd = AppShapes.bubble,
                        bottomEnd = AppShapes.bubble,
                        bottomStart = AppShapes.bubble,
                    ),
                color = scheme.surface.copy(alpha = 0.9f),
                border = androidx.compose.foundation.BorderStroke(PjmStroke.Hairline, scheme.outlineVariant),
            ) {
                MarkdownBody(text = parsed.body, onCopyCode = onCopyCode)
            }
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
internal fun ReasoningBlock(
    reasoning: String,
    iconPack: IconPack,
) {
    val scheme = MaterialTheme.colorScheme
    // rememberSaveable：这张卡在 LazyColumn 里，滚出屏幕会被回收。
    // 普通 remember 在回收时丢失展开状态，用户滚回来就发现「思考过程自己合上了」。
    var expanded by rememberSaveable { mutableStateOf(false) }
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
                    .padding(horizontal = PjmSpacing.Compact, vertical = 7.dp),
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
                modifier = Modifier.size(PjmIconSize.Button),
            )
        }
        if (expanded) {
            PjmDivider(modifier = Modifier.padding(horizontal = PjmSpacing.Compact))
            Text(
                text = reasoning,
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
                modifier =
                    Modifier
                        .heightIn(max = 240.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(start = PjmSpacing.Compact, end = PjmSpacing.Compact, top = PjmSpacing.Small, bottom = 9.dp),
            )
        }
    }
}

/**
 * Markdown 正文。
 *
 * 解析**放在后台线程**：CommonMark 的 parse 对几十 KB 的文档已是毫秒级开销。
 * 流式输出时每批 token 都要重解析，
 * 放主线程会掉帧。
 */
@Composable
internal fun MarkdownBody(
    text: String,
    onCopyCode: (String) -> Unit = {},
) {
    val blocks by rememberMarkdownBlocks(text)
    val context = LocalContext.current
    // AI 回复里的链接是不可信内容：点一下先弹卡显示完整 URL，用户确认再用浏览器打开。
    var pendingLink by remember { mutableStateOf<String?>(null) }
    val cannotOpenBrowserMsg = stringResource(R.string.chat_cannot_open_link)
    val linkPromptMsg = stringResource(R.string.chat_open_link_prompt)

    MarkdownContent(
        blocks = blocks,
        modifier = Modifier.padding(horizontal = PjmSpacing.CardPadding, vertical = PjmSpacing.CardGap),
        onCopyCode = onCopyCode,
        onLinkClick = { link ->
            // 只放行 http/https，拦掉 javascript: 等危险协议
            if (isOpenableHttpUrl(link)) pendingLink = link
        },
    )

    pendingLink?.let { url ->
        PjmAeroDialog(
            onDismissRequest = { pendingLink = null },
            title = stringResource(R.string.chat_open_link_title),
            confirmButton = {
                PrimaryActionButton(
                    text = stringResource(R.string.action_open),
                    onClick = {
                        pendingLink = null
                        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
                        runCatching { context.startActivity(intent) }
                            .onFailure { AppNoticeBus.warning(title = cannotOpenBrowserMsg) }
                    },
                )
            },
            dismissButton = {
                TextActionButton(
                    text = stringResource(R.string.action_cancel),
                    onClick = { pendingLink = null },
                )
            },
        ) {
            Text(
                text = "$linkPromptMsg\n$url",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** 只放行 http/https 的绝对 URL；其余协议（javascript:/file:/data: 等）一律拒绝打开 */
internal fun isOpenableHttpUrl(link: String): Boolean {
    val uri = runCatching { android.net.Uri.parse(link) }.getOrNull() ?: return false
    return uri.scheme?.lowercase() in setOf("http", "https") && !uri.host.isNullOrBlank()
}

/** 把文本复制到剪贴板并提示 */
@Composable
internal fun rememberCopyAction(): (String) -> Unit {
    val context = LocalContext.current
    val copiedMsg = stringResource(R.string.ai_copied)
    return remember(copiedMsg) {
        { content: String ->
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(buildSensitiveClipData("pjm_ai", content))
            AppNoticeBus.info(title = copiedMsg)
        }
    }
}
