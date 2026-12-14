package com.dhhxfggg.pjm.ui.screen.viewer

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.composables.icons.lucide.ChevronLeft
import com.composables.icons.lucide.File
import com.composables.icons.lucide.FileX
import com.composables.icons.lucide.Folder
import com.composables.icons.lucide.FolderOpen
import com.composables.icons.lucide.Image
import com.composables.icons.lucide.Lucide
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.util.ArchiveBrowser
import com.dhhxfggg.pjm.domain.util.ArchivePasswordStore
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.ui.component.PjmCircularProgress
import com.dhhxfggg.pjm.ui.component.PjmEmptyState
import com.dhhxfggg.pjm.ui.component.PjmIconButton
import com.dhhxfggg.pjm.ui.component.PjmTextField
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.ZoomableCabinetImage
import com.dhhxfggg.pjm.ui.screen.ReaderScreen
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
) {
    val context = LocalContext.current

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
            }
            is ArchiveBrowser.Listing.Failed -> {
                error = listing.message
                contentEncrypted = false
                // 「需要密码」是可重试的：切到输密码界面而不是直接报错
                needPassword = listing.message == ArchiveBrowser.REASON_NEED_PASSWORD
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

    when {
        // 点开了加密条目：先要密码，拿到再去解
        pendingEncryptedEntry != null ->
            ArchiveEntryPasswordPrompt(
                entryPath = pendingEncryptedEntry!!,
                value = entryPasswordInput,
                onValueChange = { entryPasswordInput = it },
                onSubmit = {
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
                    pendingEncryptedEntry = preview?.path
                    preview = null
                },
                onBack = { preview = null },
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
                onPasswordInput = { passwordInput = it },
                onSubmitPassword = { password = passwordInput },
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
            )
    }
}

/** 正在预览的条目：只带路径与类型，真正的字节在渲染时按需解出 */
private data class PreviewTarget(
    val path: String,
    val isImage: Boolean,
    val unsupported: Boolean = false,
)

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
    onPasswordInput: (String) -> Unit,
    onSubmitPassword: () -> Unit,
    onBack: () -> Unit,
    onEnterDir: (String) -> Unit,
    onOpenEntry: (ArchiveBrowser.ArchiveEntry) -> Unit,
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
                            stringResource(R.string.archive_need_password),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Spacer(Modifier.height(PjmSpacing.Section))
                        PjmTextField(
                            value = passwordInput,
                            onValueChange = onPasswordInput,
                            placeholder = stringResource(R.string.archive_password_hint),
                            singleLine = true,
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

@Composable
private fun ArchiveEntryRow(
    row: ArchiveBrowser.ArchiveEntry,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = PjmSpacing.Large, vertical = PjmSpacing.Roomy),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val icon =
            when {
                row.isDirectory -> Lucide.Folder
                FileUtils.isImageFile(row.name) -> Lucide.Image
                else -> Lucide.File
            }
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint =
                when {
                    row.isDirectory -> MaterialTheme.colorScheme.primary
                    FileUtils.isImageFile(row.name) -> MaterialTheme.colorScheme.tertiary
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
            modifier = Modifier.size(24.dp),
        )
        Spacer(Modifier.width(PjmSpacing.ScreenGutter))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = row.name,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!row.isDirectory && row.size > 0) {
                Text(
                    text = FileUtils.formatFileSize(row.size),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * 打开加密条目时的密码输入。
 *
 * 与「整包加密头」那种进入即拦截不同：这里已经能看到目录与文件名了，
 * 用户是**主动点开某一个文件**才被问密码 —— 这也正是文件管理器的行为。
 */
@Composable
private fun ArchiveEntryPasswordPrompt(
    entryPath: String,
    value: String,
    onValueChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onCancel: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.archive_need_password)) },
                navigationIcon = {
                    PjmIconButton(
                        icon = Lucide.ChevronLeft,
                        contentDescription = stringResource(R.string.action_back),
                        onClick = onCancel,
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
    ) { padding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(PjmSpacing.Panel),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = entryPath.substringAfterLast('/'),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(PjmSpacing.Tight))
            Text(
                text = stringResource(R.string.archive_entry_password_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(PjmSpacing.Section))
            PjmTextField(
                value = value,
                onValueChange = onValueChange,
                placeholder = stringResource(R.string.archive_password_hint),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(PjmSpacing.Section))
            PrimaryActionButton(
                text = stringResource(R.string.action_confirm),
                onClick = onSubmit,
            )
        }
    }
}

/**
 * 单个条目的预览：按需解到临时文件再交给现有查看器。
 *
 * 复用现有组件而不是新写渲染器：图片走 [ZoomableCabinetImage]（缩放/边界/双击行为
 * 与库内查看器完全一致），文本走小说阅读器（自动识别编码、章节、可调排版）。
 *
 * 加密条目先试密码本里的密码，都不行才回调 [onNeedPassword] 让用户输入 ——
 * 同一个包不该每看一次都要输一遍密码。
 */
@Composable
private fun ArchiveEntryPreview(
    archive: File,
    target: PreviewTarget,
    password: String?,
    tempDir: File,
    onNeedPassword: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    var extracted by remember(target.path) { mutableStateOf<File?>(null) }
    var failed by remember(target.path) { mutableStateOf(false) }

    LaunchedEffect(target.path, password) {
        if (target.unsupported) return@LaunchedEffect
        val name = target.path.substringAfterLast('/')
        val out = File(tempDir, name)
        // 先试显式密码，再试密码本：同一个加密包不该每看一次都要输密码
        val saved = ArchivePasswordStore.candidates(context)
        val result =
            withContext(Dispatchers.IO) {
                ArchiveBrowser.extractEntryWithSavedPassword(
                    archive = archive,
                    entryPath = target.path,
                    target = out,
                    explicitPassword = password,
                    savedPasswords = saved,
                    onPasswordHit = { hit ->
                        // 命中后挪到队首，下次更快；并记住这次成功
                        ArchivePasswordStore.touch(context, hit)
                    },
                )
            }
        when (result) {
            ArchiveBrowser.ExtractResult.Ok -> {
                if (out.exists()) extracted = out else failed = true
            }
            ArchiveBrowser.ExtractResult.NeedPassword -> {
                // 密码本里没有、用户也没给过：就地要密码，不要把用户丢回上一层
                onNeedPassword()
            }
            ArchiveBrowser.ExtractResult.Failed -> {
                failed = true
                PjmLogger.w("ArchiveBrowserScreen", "解出条目失败: ${target.path}")
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        when {
            target.unsupported ->
                Column(
                    modifier = Modifier.align(Alignment.Center).padding(PjmSpacing.Panel),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        stringResource(R.string.archive_preview_unsupported),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(PjmSpacing.Tight))
                    Text(
                        target.path.substringAfterLast('/'),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(PjmSpacing.Section))
                    Text(
                        stringResource(R.string.archive_preview_unsupported_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            failed ->
                PjmEmptyState(
                    icon = Lucide.FileX,
                    title = stringResource(R.string.archive_preview_failed),
                    modifier = Modifier.align(Alignment.Center),
                )
            extracted == null ->
                Box(modifier = Modifier.align(Alignment.Center)) { PjmCircularProgress() }
            target.isImage ->
                // 图片查看器只有画面、没有顶栏，所以左上角补一个返回键（见下方
                // 「仅在图片时补返回键」分支）。文本走 ReaderScreen —— 它自带完整顶栏
                // （返回、书名、目录、书签），这里再加一个就会与它的返回箭头和标题**叠在一起**，
                // 实测表现为两个返回图标与标题糊成一团。
                ZoomableCabinetImage(file = extracted!!, modifier = Modifier.fillMaxSize())
            else ->
                ReaderScreen(
                    file = extracted!!,
                    title = target.path.substringAfterLast('/'),
                    onBack = onBack,
                )
        }

        // 只给图片预览补返回键：ReaderScreen 自带顶栏，重复绘制会与它互相遮挡。
        if (target.isImage && extracted != null) {
            Row(
                modifier =
                    Modifier
                        .align(Alignment.TopStart)
                        .statusBarsPadding()
                        .padding(PjmSpacing.Hair),
            ) {
                PjmIconButton(
                    icon = Lucide.ChevronLeft,
                    contentDescription = stringResource(R.string.action_back),
                    onClick = onBack,
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}
