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
    onExtractEntryToCabinet: ((entryPath: String, password: String?, onNeedPassword: (Boolean) -> Unit) -> Unit)? = null,
) {
    val context = LocalContext.current

    // 解压密码框状态放在本页面顶层：不与任何 PjmAeroDialog / Scaffold 子分支绑定，
    // 解压后即便返回列表或刷新目录，密码框也不会被提前销毁。
    var extractDialogOpen by remember { mutableStateOf(false) }
    var extractPassword by remember { mutableStateOf("") }
    var extractWrongPassword by remember { mutableStateOf(false) }
    // 「解压单个条目」的待处理条目路径（null = 当前弹窗用于整包解压）
    var pendingSingleEntryExtract by remember { mutableStateOf<String?>(null) }

    // 当前所在目录（包内路径，根为空串）
    var currentDir by remember(archive.absolutePath) { mutableStateOf("") }
    // 包内路径 → 是否为目录。扁平存一张表，界面按 currentDir 过滤，
    // 这样在目录间来回切换不必重复解析压缩包中央目录。
    var entries by remember(archive.absolutePath) { mutableStateOf<List<ArchiveBrowser.ArchiveEntry>?>(null) }
    var error by remember(archive.absolutePath) { mutableStateOf<String?>(null) }
    var password by remember(archive.absolutePath) { mutableStateOf<String?>(null) }
    var passwordInput by remember(archive.absolutePath) { mutableStateOf("") }
    var needPassword by remember(archive.absolutePath) { mutableStateOf(false) }
    // 条目内容是否加密：**不影响列目录**，只在点开某个条目真正取字节时才需要密码。
    // 市面上绝大多数加密 zip/rar 只加密数据、文件名是明文，因此用户仍能先看到内容再决定。
    var contentEncrypted by remember(archive.absolutePath) { mutableStateOf(false) }
    // 打开加密条目但还没给密码时，停在这条上等用户输入（null = 没有待处理的条目）
    var pendingEncryptedEntry by remember { mutableStateOf<String?>(null) }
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
    // 加载目录（含密码重试）。注意这里只处理「连目录都列不出来」的加密头包；
    // 数据加密的包会正常返回条目列表 + encrypted=true。
    LaunchedEffect(archive.absolutePath, password) {
        entries = null
        error = null
        val listing =
            withContext(Dispatchers.IO) {
                ArchiveBrowser.list(archive, password)
            }
        when (listing) {
            is ArchiveBrowser.Listing.Ok -> {
                entries = listing.entries
                contentEncrypted = listing.encrypted
                needPassword = false
                wrongHeaderPassword = false
                // 只有密码确实能打开加密头、列出目录时才记入密码本，绝不预记错密码
                if (!password.isNullOrEmpty()) ArchivePasswordMemory.rememberHit(context, password)
            }
            is ArchiveBrowser.Listing.Failed -> {
                contentEncrypted = false
                if (password != null) {
                    // 已给了密码却仍列不出目录：多半是密码错（或加密头损坏），
                    // 保持密码输入页让用户重输，不弹原始英文异常文案，也不污染密码本。
                    needPassword = true
                    wrongHeaderPassword = true
                    error = null
                } else {
                    error = listing.message
                    needPassword = listing.message == ArchiveBrowser.REASON_NEED_PASSWORD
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
                    singlePath != null -> onExtractEntryToCabinet?.invoke(singlePath, nonBlank, retry)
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
                entryPath = pendingEncryptedEntry!!,
                value = entryPasswordInput,
                passwordWrong = entryPasswordWrong,
                onValueChange = {
                    entryPasswordInput = it
                    entryPasswordWrong = false
                },
                onSubmit = {
                    entryPasswordWrong = password.isNullOrEmpty()
                    password = entryPasswordInput
                    val path = pendingEncryptedEntry!!
                    pendingEncryptedEntry = null
                    // 用新密码重新加载目录：条目表不变，但后续按这个密码取字节
                    preview =
                        PreviewTarget(
                            path = path,
                            isImage = FileUtils.isImageFile(path.lowercase()),
                        )
                },
                onCancel = { pendingEncryptedEntry = null },
            )
        preview != null ->
            ArchiveEntryPreview(
                archive = archive,
                target = preview!!,
                password = password,
                tempDir = tempDir,
                onNeedPassword = {
                    // 解出失败且是密码问题：回到列表并就地索要密码，不把用户丢回上一层
                    if (!password.isNullOrEmpty()) entryPasswordWrong = true
                    pendingEncryptedEntry = preview?.path
                    preview = null
                },
                onBack = { preview = null },
                onExtractEntryToCabinet =
                    if (onExtractEntryToCabinet != null) {
                        {
                            pendingSingleEntryExtract = preview?.path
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
                    // 不在这里预记密码：提交给 LaunchedEffect 真正尝试打开加密头，成功后再 remember
                    password = passwordInput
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
                        contentEncrypted && password == null && previewable -> {
                            pendingEncryptedEntry = entry.path
                        }
                        previewable -> {
                            preview = PreviewTarget(entry.path, FileUtils.isImageFile(lower))
                        }
                        // 其余类型不给内嵌预览，但要让用户知道下一步能做什么
                        else -> preview = PreviewTarget(entry.path, isImage = false, unsupported = true)
                    }
                },
                onExtractToCabinet =
                    onExtractToCabinet?.let { runner ->
                        {
                            pendingSingleEntryExtract = null
                            extractWrongPassword = false
                            extractPassword = ""
                            extractDialogOpen = true
                        }
                    },
            )
    }
}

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
                            items(rows, key = { it.path }) { row ->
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
