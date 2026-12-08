package com.dhhxfggg.pjm.ui.component

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.video.VideoFrameDecoder
import com.composables.icons.lucide.File
import com.composables.icons.lucide.LockKeyholeOpen
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.ShieldCheck
import com.composables.icons.lucide.X
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.gate.ToolApprovalBus
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.domain.util.OperationTask
import com.dhhxfggg.pjm.ui.theme.PresetAmber
import com.dhhxfggg.pjm.ui.theme.PresetBiliPink
import com.dhhxfggg.pjm.ui.theme.PresetDustyBlue
import com.dhhxfggg.pjm.ui.theme.PresetForest
import com.dhhxfggg.pjm.ui.theme.PresetLavender
import com.dhhxfggg.pjm.ui.theme.PresetRose
import com.dhhxfggg.pjm.ui.theme.PresetSage
import com.dhhxfggg.pjm.ui.viewmodel.CryptoViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 主界面的全局浮层集合：应用内提示条、AI 批准卡、分享网关、密码输入、任务进度、删除确认。
 *
 * 这些组件原先以 `private @Composable` 成员函数定义在 `MainActivity` 里，
 * 但它们本质是纯 UI，与 Activity 生命周期无关。抽出来的收益是 [MainActivity] 只保留
 * 生命周期、权限与顶层装配，界面代码可以单独阅读。
 *
 * ### 状态归谁
 * 浮层**不持有**任何界面状态：所有 `mutableStateOf` 仍归 `MainActivity`，
 * 通过参数读入、通过回调写回。这样 Compose 的失效范围与拆分前完全一致
 * （状态被读取的位置在 Activity 的组合作用域里），不会出现「搬出去就不刷新」。
 */
@Composable
internal fun GatewaysOverlay(
    cryptoViewModel: CryptoViewModel,
    notice: PjmNotice?,
    onDismissNotice: () -> Unit,
    shareUris: List<Uri>?,
    onDismissShare: () -> Unit,
    passwordFileName: String?,
    onDismissPassword: () -> Unit,
) {
    // 应用内提示条放在最上层：它是一个覆盖层，不参与布局、不挤压底栏。
    // 放在这里而不是各个页面里，是为了让后台服务发来的提示在任何页面都能显示。
    PjmNoticeHost(
        notice = notice,
        onDismiss = onDismissNotice,
        modifier = Modifier.padding(top = 48.dp),
    )
    // AI 的操作批准卡也挂在最上层：请求可能在任何页面发起（含切走页签之后），
    // 挂在单个页面里会出现「卡在不在前台的页上」→ 用户看不到 → 超时按拒绝。
    val approval by ToolApprovalBus.pending.collectAsStateWithLifecycle()
    approval?.let { pending ->
        PjmToolApprovalDialog(
            request = pending,
            onResolve = { id, allow, remember ->
                ToolApprovalBus.resolve(id = id, allow = allow, rememberAlways = remember)
            },
        )
    }
    shareUris?.let { uris ->
        ShareGatewayDialog(
            onStore = {
                onDismissShare()
                cryptoViewModel.handleStore(uris)
            },
            onEncrypt = {
                onDismissShare()
                cryptoViewModel.handlePackAndEncrypt(uris)
            },
            onDismiss = onDismissShare,
        )
    }
    passwordFileName?.let { name ->
        PasswordInputDialog(
            fileName = name,
            onConfirm = { pwd ->
                onDismissPassword()
                cryptoViewModel.retryWithPassword(pwd)
            },
            // 取消只丢弃当前这个文件，并让队列把下一个待解压的加密包接着提示出来：
            // 直接清空状态会让批量分享里剩下的加密包既不解压也不报错。
            onDismiss = {
                onDismissPassword()
                cryptoViewModel.dismissPasswordPrompt()
            },
        )
    }
}

/**
 * 主界面顶部的全局进度区：并行的任务各占一张紧凑进度卡，无任务时改挂版本更新横幅。
 *
 * 之所以是 `BoxScope` 扩展：进度卡与横幅都靠 `Modifier.align(TopCenter)` 定位在
 * 内容之上，这个对齐能力由父级 `Box` 提供，写成普通 Composable 就拿不到。
 *
 * ### 卡片要能**淡出**
 * 卡片若直接按 `tasks.forEach { GlobalProgressOverlay(...) }` 渲染，就会随列表整体增删 ——
 * 任务一结束它就在下一帧消失，没有任何过渡。用户看到的是一次「闪」：
 * 一条进度条正跑到 100%，然后整块凭空没了。
 *
 * 现在包一层 [AnimatedVisibility]，并用一个 `shown` 保存最后一条任务：
 * 任务消失时 `visible=false` 触发退场，但 `shown` 还在，退场动画有内容可画。
 * 这是和提示条（[PjmNoticeHost]）同一套做法，两处观感一致。
 *
 * ### 为什么按「单卡」处理
 * 调用方（MainActivityRoot）传进来的已经是 `activeList.take(1)` —— 同一时刻
 * **只显示一条**任务（多条并排既挤又互相遮挡）。所以这里不需要为多任务
 * 维护一张 map，按单卡处理既简单又不会出错。
 */
@Composable
internal fun BoxScope.GlobalProgressHost(tasks: List<OperationTask>) {
    val current = tasks.firstOrNull()
    // shown 保留最后一条任务：退场动画期间 current 已是 null，
    // 全靠它把卡片内容继续画出来。
    var shown by remember { mutableStateOf<OperationTask?>(null) }
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(current) {
        if (current != null) {
            shown = current
            visible = true
        } else {
            visible = false
        }
    }

    AnimatedVisibility(
        visible = visible,
        modifier = Modifier.align(Alignment.TopCenter),
        // 进场从上方滑入 + 淡入：进度卡是从顶栏「掉下来」的，
        // 直接出现会让顶部内容突然被推开一截。
        enter =
            fadeIn(tween(PROGRESS_ENTER_MS)) +
                slideInVertically(tween(PROGRESS_ENTER_MS)) { -it / 2 },
        // 退场只淡出、不滑走：滑走时卡片会经过底下内容，
        // 而它是一块不透明的浮层，扫过去像一块污渍。
        exit = fadeOut(tween(PROGRESS_EXIT_MS)),
    ) {
        shown?.let { task ->
            GlobalProgressOverlay(
                progress = task.progress,
                message = task.message,
                isIndeterminate = task.isIndeterminate,
                stages = task.stages,
                onCancel = { CabinetManager.requestCancelTask(task.taskId) },
            )
        }
    }

    // 顶部版本更新提示：有任务时压制（避免与进度卡重叠）。
    //
    // 这里**不能**用 `if (tasks.isEmpty())` 包住 —— 那会让横幅在任务开始/结束时
    // 直接增删组合，它自己那套淡入淡出（见 UpdateNoticeBanner）永远播不完。
    // 改成常驻组合 + 一个「被压制」参数，让横幅自己决定显隐。
    UpdateNoticeBanner(
        modifier = Modifier.align(Alignment.TopCenter),
        suppressed = current != null,
    )
}

/** 进度卡进场时长 */
private const val PROGRESS_ENTER_MS = 220

/** 进度卡退场时长（与 [PjmNoticeHost] 的 220ms 对齐，两处观感一致） */
private const val PROGRESS_EXIT_MS = 220

/**
 * 终极隐私层：盖住整个内容区的大号盾牌图标。
 *
 * 遮罩必须不透明或高模糊 —— 缩略图、文件名、播放画面都在底下。
 */
@Composable
internal fun PrivacyShieldOverlay() {
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                // Modifier.blur 只在 API 31+ 生效（低版本是 no-op）。
                // 低版本上如果还留 10% 透明，遮罩等于没有：
                // 缩略图、文件名、播放画面全都清晰可读。
                // 没有真正的模糊可用时，必须用不透明遮罩把它们彻底盖住。
                .background(
                    MaterialTheme.colorScheme.surface.copy(
                        alpha = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) 0.1f else 1f,
                    ),
                ),
        contentAlignment = Alignment.Center,
    ) {
        // 仅展示一个大图标引导
        Icon(
            Lucide.ShieldCheck,
            null,
            Modifier.size(120.dp),
            tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.8f),
        )
    }
}

@Composable
internal fun GlobalProgressOverlay(
    progress: Float,
    message: String,
    isIndeterminate: Boolean = false,
    stages: List<Float> = emptyList(),
    onCancel: (() -> Unit)? = null,
) {
    val animatedProgress by animateFloatAsState(targetValue = progress, label = "SmoothProg")
    Card(
        // 卡片紧凑化 —— 上下仅 2dp 外边距，多个进度条堆叠时不产生大间距/错位
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp).statusBarsPadding(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.98f)),
        elevation = CardDefaults.cardElevation(8.dp),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (isIndeterminate) {
                    // 不确定进度：无限循环圆环，不显示百分比
                    PjmCircularProgress(size = 22.dp, strokeWidth = 3.dp)
                } else {
                    PjmCircularProgress(progress = animatedProgress, size = 22.dp, strokeWidth = 3.dp)
                }
                Spacer(Modifier.width(12.dp))
                Text(
                    message,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(Modifier.width(8.dp))
                if (!isIndeterminate) {
                    Text("${(progress * 100).toInt()}%", style = MaterialTheme.typography.labelSmall)
                }
                if (onCancel != null) {
                    Spacer(Modifier.width(4.dp))
                    // 核心新增：任务取消按钮 —— 进度条卡住时可随时中断
                    PjmIconButton(
                        icon = Lucide.X,
                        contentDescription = stringResource(R.string.content_desc_cancel_task),
                        onClick = onCancel,
                        iconSize = 16.dp,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            when {
                isIndeterminate ->
                    // 不确定进度：无限循环线性条
                    PjmLinearProgress(modifier = Modifier.fillMaxWidth())

                stages.size >= 2 ->
                    // 分阶段任务：一条进度条切成彩色分段，依次点亮，进度只会向前
                    StagedProgressBar(progress = animatedProgress, stages = stages)

                else ->
                    PjmLinearProgress(progress = animatedProgress, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

/**
 * 分阶段进度条：把一条进度条按 [stages] 的累计边界切成若干彩色分段。
 *
 * 轨道色表示尚未完成，各分段按自身完成比例填充自己的颜色 ——
 * 用户看到「精确查重 / 图片指纹 / 候选比对 / 分组收尾」依次点亮，
 * 而不是对着一条单色进度条猜现在卡在哪。
 */
@Composable
internal fun StagedProgressBar(
    progress: Float,
    stages: List<Float>,
    modifier: Modifier = Modifier,
) {
    // 分阶段配色：色相彼此拉开（蓝 / 橙 / 玫红 / 绿 / 紫 / 粉 / 深绿），
    // 相邻阶段一眼能区分；任务阶段多于 7 个时循环使用。
    val colors =
        listOf(
            PresetDustyBlue,
            PresetAmber,
            PresetRose,
            PresetSage,
            PresetLavender,
            PresetBiliPink,
            PresetForest,
        )
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.75f)),
    ) {
        Row(Modifier.fillMaxSize()) {
            stages.forEachIndexed { index, boundary ->
                val start = if (index == 0) 0f else stages[index - 1]
                val end = boundary.coerceIn(start, 1f)
                val span = end - start
                if (span > 0f) {
                    // 段与段之间留 1dp 缝隙，让「分类」在视觉上是硬的边界而不是渐变的色块
                    Box(
                        Modifier
                            .weight(span)
                            .fillMaxHeight()
                            .padding(end = if (index == stages.lastIndex) 0.dp else 1.dp),
                    ) {
                        val filled = ((progress - start) / span).coerceIn(0f, 1f)
                        if (filled > 0f) {
                            Box(
                                Modifier
                                    .fillMaxWidth(filled)
                                    .fillMaxHeight()
                                    .background(colors[index % colors.size]),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PasswordInputDialog(
    fileName: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var password by remember { mutableStateOf("") }
    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.dialog_title_encrypted_archive),
        icon = { Icon(Lucide.LockKeyholeOpen, null, tint = MaterialTheme.colorScheme.primary) },
        confirmButton = {
            PrimaryActionButton(
                text = stringResource(R.string.action_confirm),
                enabled = password.isNotEmpty(),
                onClick = { onConfirm(password) },
            )
        },
        dismissButton = {
            TextActionButton(text = stringResource(R.string.action_cancel), onClick = onDismiss)
        },
    ) {
        Column {
            Text(stringResource(R.string.dialog_msg_password_required, fileName), style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(16.dp))
            EnhancedPasswordInput(password = password, onPasswordChange = { password = it })
        }
    }
}

@Composable
internal fun ShareGatewayDialog(
    onStore: () -> Unit,
    onEncrypt: () -> Unit,
    onDismiss: () -> Unit,
) {
    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.share_to_pjm),
        confirmButton = {
            PrimaryActionButton(
                text = stringResource(R.string.action_store_and_classify),
                modifier = Modifier.fillMaxWidth(),
                onClick = onStore,
            )
        },
        dismissButton = {
            // 次选动作：与主操作同样铺满、同样醒目层级差一档。
            // 这里原本是 Material 的 OutlinedButton，边框色走 outlineVariant，
            // 在深色档几乎看不见，和上面的实心主按钮并排时主次完全颠倒。
            TonalActionButton(
                text = stringResource(R.string.action_pack_and_encrypt),
                modifier = Modifier.fillMaxWidth(),
                onClick = onEncrypt,
            )
        },
    ) {
        Text(stringResource(R.string.dialog_msg_new_file_found), style = MaterialTheme.typography.bodyMedium)
    }
}

/**
 * 自定义删除原件确认弹窗（当系统删除弹窗无法弹出时的回退路径）。
 *
 * @param uris 待删除的原件列表
 * @param onDismiss 用户选择保留原件
 * @param onConfirm 用户确认删除，回调参数为待删除列表
 */
@Composable
internal fun DeleteOriginalConfirmDialog(
    uris: List<Uri>,
    onDismiss: () -> Unit,
    onConfirm: (List<Uri>) -> Unit,
) {
    PjmAeroDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.dialog_title_delete_original),
        confirmButton = {
            DangerConfirmButton(
                text = stringResource(R.string.action_confirm_delete),
                onClick = { onConfirm(uris) },
            )
        },
        dismissButton = {
            TextActionButton(
                text = stringResource(R.string.action_keep_original),
                onClick = onDismiss,
            )
        },
    ) {
        // 与"清理重复文件"对话框一致 —— 展示可滚动的文件列表（缩略图+文件名+大小），
        // 数量多时可上下滚动查看全部，不会因为数量多而看不到要删除哪些。
        val context = LocalContext.current
        Column(Modifier.fillMaxWidth()) {
            Text(
                stringResource(R.string.dialog_msg_delete_original_count, uris.size),
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(8.dp))
            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                // key 用 uri 字符串：列表重排/插入时让 Compose 认出同一个条目，
                // 避免缩略图和状态跟着位置乱跳。
                items(uris, key = { it.toString() }) { uri ->
                    DeleteCandidateRow(context, uri)
                }
            }
        }
    }
}

/**
 * 删除原件确认弹窗中的单行条目：缩略图 + 文件名 + 大小。
 * 与"清理重复文件"对话框条目风格一致（可滚动列表，数量多时也能查看全部）。
 */
@Composable
internal fun DeleteCandidateRow(
    context: Context,
    uri: Uri,
) {
    // getFileName / getFileSize 都是 ContentResolver query（跨进程调用），
    // 不能在组合期同步跑 —— 一次弹 200 行的删除确认会把首帧卡住。
    // 所以用 remember(uri) + IO 异步补齐：先用 uri 末段兜底，拿到真实名字/大小再刷新。
    var fileName by remember(uri) { mutableStateOf(uri.lastPathSegment?.substringAfterLast('/').orEmpty()) }
    var fileSize by remember(uri) { mutableStateOf(-1L) }
    LaunchedEffect(uri) {
        val (name, size) =
            withContext(Dispatchers.IO) {
                val resolvedName = runCatching { FileUtils.getFileName(context, uri) }.getOrNull()
                val resolvedSize = runCatching { FileUtils.getFileSize(context, uri) }.getOrDefault(-1L)
                resolvedName to resolvedSize
            }
        if (!name.isNullOrBlank()) fileName = name
        if (size >= 0L) fileSize = size
    }
    var loadFailed by remember(uri) { mutableStateOf(false) }
    // 复用 FileUtils 的判定（#125）：自己再硬编码一份视频扩展名列表必然与
    // FileUtils.VIDEO_EXT 不同步（漏 m4v/3gp/ts 等），同一文件两处判定不同。
    val isVideo = FileUtils.isVideoFile(fileName)

    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                Modifier
                    .size(52.dp)
                    .clip(MaterialTheme.shapes.medium)
                    .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            if (loadFailed) {
                Icon(Lucide.File, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(14.dp))
            } else {
                AsyncImage(
                    model =
                        if (isVideo) {
                            ImageRequest
                                .Builder(context)
                                .data(uri)
                                .decoderFactory(VideoFrameDecoder.Factory())
                                .size(104, 104)
                                .build()
                        } else {
                            ImageRequest
                                .Builder(context)
                                .data(uri)
                                .size(104, 104)
                                .crossfade(true)
                                .build()
                        },
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                    onState = { state -> if (state is AsyncImagePainter.State.Error) loadFailed = true },
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(fileName, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                if (fileSize >= 0L) FileUtils.formatFileSize(fileSize) else "",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
