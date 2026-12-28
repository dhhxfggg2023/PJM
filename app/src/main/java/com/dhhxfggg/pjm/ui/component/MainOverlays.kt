package com.dhhxfggg.pjm.ui.component

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.video.VideoFrameDecoder
import com.composables.icons.lucide.File
import com.composables.icons.lucide.LockKeyholeOpen
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.ShieldCheck
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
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
    passwordIsWrongPassword: Boolean = false,
) {
    // 应用内提示条放在最上层：它是一个覆盖层，不参与布局、不挤压底栏。
    // 放在这里而不是各个页面里，是为了让后台服务发来的提示在任何页面都能显示。
    PjmNoticeHost(
        notice = notice,
        onDismiss = onDismissNotice,
        modifier = Modifier.padding(top = 48.dp),
    )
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
            isWrongPassword = passwordIsWrongPassword,
        )
    }
}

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
internal fun PasswordInputDialog(
    fileName: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    isWrongPassword: Boolean = false,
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
            if (isWrongPassword) {
                Spacer(Modifier.height(PjmSpacing.Tight))
                Text(
                    text = stringResource(R.string.password_wrong_retry),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Spacer(Modifier.height(PjmSpacing.ScreenGutter))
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
            Spacer(Modifier.height(PjmSpacing.Small))
            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                verticalArrangement = Arrangement.spacedBy(PjmSpacing.Tight),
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
        modifier = Modifier.fillMaxWidth().padding(vertical = PjmSpacing.Micro),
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
                Icon(Lucide.File, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(PjmSpacing.Roomy))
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
        Spacer(Modifier.width(PjmSpacing.Compact))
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
