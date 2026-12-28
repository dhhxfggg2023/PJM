@file:Suppress("DEPRECATION")

package com.dhhxfggg.pjm.ui.screen.viewer

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import com.composables.icons.lucide.ArchiveRestore
import com.composables.icons.lucide.ChevronLeft
import com.composables.icons.lucide.File
import com.composables.icons.lucide.FileX
import com.composables.icons.lucide.FolderOpen
import com.composables.icons.lucide.Lucide
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.util.ArchiveBrowser
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.ui.component.PjmCircularProgress
import com.dhhxfggg.pjm.ui.component.PjmEmptyState
import com.dhhxfggg.pjm.ui.component.PjmIconButton
import com.dhhxfggg.pjm.ui.component.PjmTextField
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * 压缩包内容浏览：像文件夹一样逐层进入，图片与文本可直接打开看。
 *
 * ### 为什么需要它
 * 压缩包里有东西这件事，用户只能靠解压出来才知道。但为了看一张图而解压整个
 * 2 GB 的包，既慢又要双倍空间。这里只按需解出**当前点开的那一个条目**到缓存，
 * 看完即删，压缩包本身不动。
 *
 * ### 能力边界（诚实记录）
 * - 可预览：图片（含缩放）、文本（走小说阅读器，自动识别编码）
 * - 不可预览：音视频、可执行文件等 —— 给出「解压后打开」的明确出路，不假装能看。
 *   音视频在压缩包里需要流式解码，rar/7z 的随机访问代价很高，做成「有的能放有的不能」
 *   比明确告知更糟。
 * - 加密包：需要密码。密码输入放在列表加载失败时提示，不在进入时预先索取。
 *
 * @param archive 压缩包文件
 * @param title  顶栏标题（通常是压缩包的显示名）
 * @param onBack 返回上一页
 */
@Composable
internal fun ArchiveBrowserScreen(
    archive: File,
    title: String,
    onBack: () -> Unit,
    /** 库内压缩包「解压到资源柜」动作；null 表示非库内入口（如附件预览）不显示该按钮 */
    onExtractToCabinet: ((String?, (Boolean) -> Unit) -> Unit)? = null,
    /** 库内场景下把**单个条目**解压到资源柜的动作（由外层注入 ViewModel 调用） */
    onExtractEntryToCabinet: ((entryPath: String, ordinal: Int, password: String?, onNeedPassword: (Boolean) -> Unit) -> Unit)? = null,
) {
    val context = LocalContext.current

    // 解压密码框状态放在本页面顶层：不与任何 PjmAeroDialog / Scaffold 子分支绑定，
    // 解压后即便返回列表或刷新目录，密码框也不会被提前销毁。
    var extractDialogOpen by remember { mutableStateOf(false) }
    var extractPassword by remember { mutableStateOf("") }
    var extractWrongPassword by remember { mutableStateOf(false) }
    // 「解压单个条目」的待处理条目路径（null = 当前弹窗用于整包解压）
    // 单条目解压目标：路径 + 中央目录序号（同名条目必须用序号区分）
    var pendingSingleEntryExtract by remember { mutableStateOf<Pair<String, Int>?>(null) }

    // 当前所在目录（包内路径，根为空串）
    var currentDir by remember(archive.absolutePath) { mutableStateOf("") }
    // 包内路径 → 是否为目录。扁平存一张表，界面按 currentDir 过滤，
    // 这样在目录间来回切换不必重复解析压缩包中央目录。
    var entries by remember(archive.absolutePath) { mutableStateOf<List<ArchiveBrowser.ArchiveEntry>?>(null) }
    var error by remember(archive.absolutePath) { mutableStateOf<String?>(null) }
    // headerPassword 仅用于「连文件名都加密」的目录头；entryPassword 仅用于解当前单个条目，二者不混用
    var headerPassword by remember(archive.absolutePath) { mutableStateOf<String?>(null) }
    var headerAttempt by remember(archive.absolutePath) { mutableIntStateOf(0) }
    var entryPassword by remember(archive.absolutePath) { mutableStateOf<String?>(null) }
    var passwordInput by remember(archive.absolutePath) { mutableStateOf("") }
    var needPassword by remember(archive.absolutePath) { mutableStateOf(false) }
    // 条目内容是否加密：**不影响列目录**，只在点开某个条目真正取字节时才需要密码。
    // 市面上绝大多数加密 zip/rar 只加密数据、文件名是明文，因此用户仍能先看到内容再决定。
    var contentEncrypted by remember(archive.absolutePath) { mutableStateOf(false) }
    // 打开加密条目但还没给密码时，停在这条上等用户输入（保存目标条目引用以保留 ordinal）
    var pendingEncryptedEntry by remember { mutableStateOf<ArchiveBrowser.ArchiveEntry?>(null) }
    var entryPasswordInput by remember { mutableStateOf("") }
    var entryPasswordWrong by remember { mutableStateOf(false) }

    // 正在预览的条目（null = 只显示列表）
    var preview by remember { mutableStateOf<PreviewTarget?>(null) }

    // 解出临时文件的目录：每次进入本页用一个独立子目录，
    // 页面销毁时整体删除，避免残留（压缩包内容可能很大）。
    val tempDir =
        remember(archive.absolutePath) {
            File(context.cacheDir, "pjm_archive_preview").let { root ->
                File(root, UUID.randomUUID().toString().take(8)).apply { runCatching { mkdirs() } }
            }
        }
    DisposableEffect(tempDir) {
        onDispose {
            // 离开本页就清干净：这些只是「看一眼」的副本，没有任何保留价值
            runCatching { tempDir.deleteRecursively() }
        }
    }

    var wrongHeaderPassword by remember(archive.absolutePath) { mutableStateOf(false) }
    // 只有「无密码列目录被明确拒绝（REASON_NEED_PASSWORD）」后才允许把 headerPassword 视为已验证的加密头密码；
    // 内容加密的 zip/7z 无密码也能列出条目（encrypted=true），不会进入这个状态，也就不会把错密码记进密码本。
    var headerLockedWithoutPassword by remember(archive.absolutePath) { mutableStateOf(false) }
    // 加载目录（含密码重试）。注意这里只处理「连目录都列不出来」的加密头包；
    // 数据加密的包会正常返回条目列表 + encrypted=true（这种包用错密码 list 也返回 Ok，绝不能据此记密码）。
    LaunchedEffect(archive.absolutePath, headerPassword, headerAttempt) {
        entries = null
        error = null
        val listing =
            withContext(Dispatchers.IO) {
                ArchiveBrowser.list(archive, headerPassword)
            }
        when (listing) {
            is ArchiveBrowser.Listing.Ok -> {
                if (shouldRememberHeaderPassword(listing, headerLockedWithoutPassword, headerPassword)) {
                    ArchivePasswordMemory.rememberHit(context, headerPassword)
                }
                if (headerPassword.isNullOrEmpty()) headerLockedWithoutPassword = false
                entries = listing.entries
                contentEncrypted = listing.encrypted
                needPassword = false
                wrongHeaderPassword = false
            }
            is ArchiveBrowser.Listing.Failed -> {
                contentEncrypted = false
                if (listing.message == ArchiveBrowser.REASON_NEED_PASSWORD) {
                    error = null
                    needPassword = true
                    wrongHeaderPassword = !headerPassword.isNullOrEmpty()
                    if (headerPassword.isNullOrEmpty()) headerLockedWithoutPassword = true
                } else {
                    error = listing.message
                    needPassword = false
                }
            }
        }
    }

    // 返回键：预览中先退预览，子目录中先退上级，最后才退出本页
    BackHandler(enabled = preview != null || currentDir.isNotEmpty() || pendingEncryptedEntry != null) {
        when {
            preview != null -> preview = null
            pendingEncryptedEntry != null -> pendingEncryptedEntry = null
            else -> currentDir = currentDir.substringBeforeLast('/', "")
        }
    }

    if (extractDialogOpen && (onExtractToCabinet != null || onExtractEntryToCabinet != null)) {
        ArchiveExtractPasswordDialog(
            archiveName = title,
            password = extractPassword,
            onPasswordChange = {
                extractPassword = it
                extractWrongPassword = false
            },
            wrongPassword = extractWrongPassword,
            onConfirm = { pwd ->
                val nonBlank = pwd.ifEmpty { null }
                val singlePath = pendingSingleEntryExtract
                val retry: (Boolean) -> Unit = { wrong ->
                    // 保留 singlePath 供密码错误后就地重试：不能在触发时就把 pendingSingleEntryExtract 清掉，
                    // 否则单条目解压在重试第二次时会退化成整包解压。
                    pendingSingleEntryExtract = singlePath
                    extractWrongPassword = wrong
                    extractPassword = ""
                    extractDialogOpen = true
                }
                when {
                    singlePath != null -> onExtractEntryToCabinet?.invoke(singlePath.first, singlePath.second, nonBlank, retry)
                    else -> onExtractToCabinet?.invoke(nonBlank, retry)
                }
                extractDialogOpen = false
            },
            onDismiss = {
                pendingSingleEntryExtract = null
                extractDialogOpen = false
            },
        )
    }

    when {
        // 点开了加密条目：先要密码，拿到再去解
        pendingEncryptedEntry != null ->
            ArchiveEntryPasswordPrompt(
                entryPath = pendingEncryptedEntry!!.path,
                value = entryPasswordInput,
                passwordWrong = entryPasswordWrong,
                onValueChange = {
                    entryPasswordInput = it
                    entryPasswordWrong = false
                },
                onSubmit = {
                    val entry = pendingEncryptedEntry
                    if (entry != null) {
                        // 提交时还不确定密码对错，不能预先标错；真正的错误由提取结果回调 onNeedPassword 设置
                        entryPasswordWrong = false
                        entryPassword = entryPasswordInput
                        pendingEncryptedEntry = null
                        preview =
                            PreviewTarget(
                                path = entry.path,
                                isImage = FileUtils.isImageFile(entry.path.lowercase()),
                                ordinal = entry.ordinal,
                            )
                    }
                },
                onCancel = { pendingEncryptedEntry = null },
            )
        preview != null ->
            ArchiveEntryPreview(
                archive = archive,
                target = preview!!,
                password = entryPassword,
                tempDir = tempDir,
                onNeedPassword = {
                    // 解出失败且是密码问题：回到列表并就地索要密码，不把用户丢回上一层。
                    // 只有确实试过一把非空密码才标红，避免「第一次输密码就显示错误」。
                    val tried = !entryPassword.isNullOrEmpty()
                    if (tried) entryPasswordWrong = true
                    entryPassword = null
                    pendingEncryptedEntry =
                        preview?.let { ArchiveBrowser.ArchiveEntry(it.path, 0L, isDirectory = false, ordinal = it.ordinal) }
                    preview = null
                },
                onBack = { preview = null },
                onExtractEntryToCabinet =
                    if (onExtractEntryToCabinet != null) {
                        {
                            pendingSingleEntryExtract = preview?.let { p -> p.path to p.ordinal }
                            extractWrongPassword = false
                            extractPassword = ""
                            extractDialogOpen = true
                        }
                    } else {
                        null
                    },
            )
        else ->
            ArchiveListScaffold(
                title = title,
                currentDir = currentDir,
                archiveName = archive.name,
                entries = entries,
                error = error,
                needPassword = needPassword,
                passwordInput = passwordInput,
                passwordWrong = wrongHeaderPassword,
                onPasswordInput = {
                    passwordInput = it
                    wrongHeaderPassword = false
                },
                onSubmitPassword = {
                    // 空密码不提交；用 headerAttempt 保证重复提交同一密码也会重新尝试列目录
                    wrongHeaderPassword = false
                    if (passwordInput.isNotEmpty()) {
                        headerPassword = passwordInput
                        headerAttempt++
                    }
                },
                onBack = {
                    if (currentDir.isEmpty()) {
                        onBack()
                    } else {
                        currentDir = currentDir.substringBeforeLast('/', "")
                    }
                },
                onEnterDir = { dir -> currentDir = dir },
                onOpenEntry = { entry ->
                    val lower = entry.path.lowercase()
                    val previewable = FileUtils.isImageFile(lower) || FileUtils.isTextFile(lower)
                    when {
                        // 加密包先要密码：拿不到密码连字节都解不出来，进去只会是空白页
                        contentEncrypted && entryPassword == null && previewable -> {
                            entryPasswordInput = ""
                            entryPasswordWrong = false
                            pendingEncryptedEntry = entry
                        }
                        previewable -> {
                            entryPasswordWrong = false
                            preview = PreviewTarget(entry.path, FileUtils.isImageFile(lower), ordinal = entry.ordinal)
                        }
                        // 其余类型不给内嵌预览，但要让用户知道下一步能做什么
                        else -> {
                            preview = PreviewTarget(entry.path, isImage = false, unsupported = true, ordinal = entry.ordinal)
                        }
                    }
                },
                onExtractToCabinet =
                    onExtractToCabinet?.let { runner ->
                        {
                            pendingSingleEntryExtract = null
                            extractWrongPassword = false
                            extractPassword = ""
                            // 明文包（无加密条目、且列目录未用密码）直接解压，不弹「已加密请输入密码」
                            if (!contentEncrypted && headerPassword.isNullOrEmpty()) {
                                runner(null) { wrong ->
                                    extractWrongPassword = wrong
                                    extractDialogOpen = true
                                }
                            } else {
                                extractDialogOpen = true
                            }
                        }
                    },
            )
    }
}

/**
 * 目录头密码是否可以记入密码本：仅当此前无密码列目录确实因加密头失败（[headerLocked]），
 * 随后用非空密码成功列出目录时才成立。内容加密的包无密码也能列出目录，不满足此前提，绝不误记。
 */
internal fun shouldRememberHeaderPassword(
    listing: ArchiveBrowser.Listing,
    headerLocked: Boolean,
    headerPassword: String?,
): Boolean = listing is ArchiveBrowser.Listing.Ok && headerLocked && !headerPassword.isNullOrEmpty()

/**
 * 压缩包内目录列表。
 *
 * 只列**当前层级**的直接子项：包内路径是扁平字符串，这里按 `/` 切分还原层级，
 * 把「前缀为 currentDir/ 且剩余部分不含 /」的条目取出来。
 */
@Composable
private fun ArchiveListScaffold(
    title: String,
    currentDir: String,
    archiveName: String,
    entries: List<ArchiveBrowser.ArchiveEntry>?,
    error: String?,
    needPassword: Boolean,
    passwordInput: String,
    passwordWrong: Boolean = false,
    onPasswordInput: (String) -> Unit,
    onSubmitPassword: () -> Unit,
    onBack: () -> Unit,
    onEnterDir: (String) -> Unit,
    onOpenEntry: (ArchiveBrowser.ArchiveEntry) -> Unit,
    onExtractToCabinet: (() -> Unit)? = null,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            text = if (currentDir.isEmpty()) archiveName else currentDir,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = {
                    PjmIconButton(
                        icon = Lucide.ChevronLeft,
                        contentDescription = stringResource(R.string.action_back),
                        onClick = onBack,
                    )
                },
                actions = {
                    if (onExtractToCabinet != null) {
                        PjmIconButton(
                            icon = Lucide.ArchiveRestore,
                            contentDescription = stringResource(R.string.action_extract_to_cabinet),
                            onClick = onExtractToCabinet,
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            when {
                needPassword -> {
                    // 加密包：只在这里索取密码，不在进入时预先弹窗
                    Column(
                        modifier = Modifier.align(Alignment.Center).padding(PjmSpacing.Panel),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            if (passwordWrong) stringResource(R.string.error_extract_password_wrong, archiveName) else stringResource(R.string.archive_need_password),
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (passwordWrong) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(PjmSpacing.Section))
                        PjmTextField(
                            value = passwordInput,
                            onValueChange = onPasswordInput,
                            placeholder = stringResource(R.string.archive_password_hint),
                            isError = passwordWrong,
                            keyboardOptions =
                                androidx.compose.foundation.text.KeyboardOptions(
                                    imeAction = androidx.compose.ui.text.input.ImeAction.Done,
                                    autoCorrectEnabled = false,
                                ),
                            keyboardActions =
                                androidx.compose.foundation.text.KeyboardActions(
                                    onDone = { if (passwordInput.isNotEmpty()) onSubmitPassword() },
                                ),
                            singleLine = true,
                            visualTransformation =
                                androidx.compose.ui.text.input
                                    .PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(PjmSpacing.Section))
                        PrimaryActionButton(
                            text = stringResource(R.string.action_confirm),
                            onClick = onSubmitPassword,
                        )
                    }
                }
                error != null -> {
                    PjmEmptyState(
                        icon = Lucide.FileX,
                        title = error,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }
                entries == null -> {
                    Box(modifier = Modifier.align(Alignment.Center)) {
                        PjmCircularProgress()
                    }
                }
                else -> {
                    val rows = remember(entries, currentDir) { ArchiveBrowser.childEntries(entries, currentDir) }
                    if (rows.isEmpty()) {
                        PjmEmptyState(
                            icon = Lucide.FolderOpen,
                            title = stringResource(R.string.archive_empty_dir),
                            modifier = Modifier.align(Alignment.Center),
                        )
                    } else {
                        LazyColumn(modifier = Modifier.fillMaxSize()) {
                            // key 必须唯一：zip 规范允许同名条目，只用 path 会触发 Compose「Key was already used」崩溃
                            items(rows, key = { "${it.path}#${it.ordinal}" }) { row ->
                                ArchiveEntryRow(
                                    row = row,
                                    onClick = {
                                        if (row.isDirectory) onEnterDir(row.path.trimEnd('/')) else onOpenEntry(row)
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
