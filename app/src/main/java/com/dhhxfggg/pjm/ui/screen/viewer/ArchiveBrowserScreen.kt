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

    // 加载目录（含密码重试）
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
                needPassword = false
            }
            is ArchiveBrowser.Listing.Failed -> {
                error = listing.message
                // 「需要密码」是可重试的：切到输密码界面而不是直接报错
                needPassword = listing.message == ArchiveBrowser.REASON_NEED_PASSWORD
            }
        }
    }

    // 返回键：预览中先退预览，子目录中先退上级，最后才退出本页
    BackHandler(enabled = preview != null || currentDir.isNotEmpty()) {
        if (preview != null) {
            preview = null
        } else {
            currentDir = currentDir.substringBeforeLast('/', "")
        }
    }

    when (val target = preview) {
        null -> {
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
                    when {
                        FileUtils.isImageFile(lower) || FileUtils.isTextFile(lower) -> {
                            preview = PreviewTarget(entry.path, FileUtils.isImageFile(lower))
                        }
                        // 其余类型不给内嵌预览，但要让用户知道下一步能做什么
                        else -> preview = PreviewTarget(entry.path, isImage = false, unsupported = true)
                    }
                },
            )
        }
        else -> {
            ArchiveEntryPreview(
                archive = archive,
                target = target,
                password = password,
                tempDir = tempDir,
                onBack = { preview = null },
            )
        }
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
                        modifier = Modifier.align(Alignment.Center).padding(24.dp),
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
                .padding(horizontal = 20.dp, vertical = 14.dp),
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
        Spacer(Modifier.width(16.dp))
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
 * 单个条目的预览：按需解到临时文件再交给现有查看器。
 *
 * 复用现有组件而不是新写渲染器：图片走 [ZoomableCabinetImage]（缩放/边界/双击行为
 * 与库内查看器完全一致），文本走小说阅读器（自动识别编码、章节、可调排版）。
 */
@Composable
private fun ArchiveEntryPreview(
    archive: File,
    target: PreviewTarget,
    password: String?,
    tempDir: File,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    var extracted by remember(target.path) { mutableStateOf<File?>(null) }
    var failed by remember(target.path) { mutableStateOf(false) }

    LaunchedEffect(target.path) {
        if (target.unsupported) return@LaunchedEffect
        val name = target.path.substringAfterLast('/')
        val out = File(tempDir, name)
        val ok =
            withContext(Dispatchers.IO) {
                ArchiveBrowser.extractEntry(archive, target.path, out, password = password)
            }
        if (ok && out.exists()) {
            extracted = out
        } else {
            failed = true
            PjmLogger.w("ArchiveBrowserScreen", "解出条目失败: ${target.path}")
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        when {
            target.unsupported ->
                Column(
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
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
                ZoomableCabinetImage(file = extracted!!, modifier = Modifier.fillMaxSize())
            else ->
                ReaderScreen(
                    file = extracted!!,
                    title = target.path.substringAfterLast('/'),
                    onBack = onBack,
                )
        }

        // 预览页自己的返回键压在内容之上：图片/文本查看器各自也可能有返回处理，
        // 这里只在本页左上角给一个明确出口，避免用户在图片全屏时找不到怎么回列表。
        if (!target.unsupported) {
            Row(
                modifier =
                    Modifier
                        .align(Alignment.TopStart)
                        .statusBarsPadding()
                        .padding(4.dp),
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
