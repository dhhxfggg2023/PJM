package com.dhhxfggg.pjm.ui.screen.viewer

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import com.composables.icons.lucide.ChevronLeft
import com.composables.icons.lucide.FileX
import com.composables.icons.lucide.Lucide
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.util.ArchiveBrowser
import com.dhhxfggg.pjm.domain.util.ArchivePasswordStore
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.ui.component.PjmCircularProgress
import com.dhhxfggg.pjm.ui.component.PjmEmptyState
import com.dhhxfggg.pjm.ui.component.PjmIconButton
import com.dhhxfggg.pjm.ui.component.ZoomableCabinetImage
import com.dhhxfggg.pjm.ui.screen.ReaderScreen
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 正在预览的条目：只带路径与类型，真正的字节在渲染时按需解出。
 */
internal data class PreviewTarget(
    val path: String,
    val isImage: Boolean,
    val unsupported: Boolean = false,
    val ordinal: Int = -1,
)

/**
 * 单个条目的预览：按需解到临时文件再交给现有查看器。
 *
 * 复用现有组件而不是新写渲染器：图片走 [ZoomableCabinetImage]（缩放/边界/双击行为
 * 与库内查看器完全一致），文本走小说阅读器（自动识别编码、章节、可调排版）。
 *
 * 加密条目先试密码本里的密码，都不行才回调 [onNeedPassword] 让用户输入 ——
 * 同一个包不该每看一次都要输一遍密码。
 *
 * ### 为什么单独一个文件
 *
 * 浏览页本身已经接近类大小上限，而预览是**独立职责**：
 * 「按需解一个条目并渲染它」与「列出目录、索要密码」互不相干。
 */
@Composable
internal fun ArchiveEntryPreview(
    archive: File,
    target: PreviewTarget,
    password: String?,
    tempDir: File,
    onNeedPassword: () -> Unit,
    onBack: () -> Unit,
    /** 库内场景下的「把此条目解压到资源柜」入口；null 表示不显示 */
    onExtractEntryToCabinet: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    var extracted by remember(target.path, target.ordinal) { mutableStateOf<File?>(null) }
    var failed by remember(target.path, target.ordinal) { mutableStateOf(false) }

    LaunchedEffect(target.path, target.ordinal, password) {
        extracted = null
        failed = false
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
                    entryOrdinal = target.ordinal,
                    onPasswordHit = { hit ->
                        // 命中说明这个密码确实解开了内容 —— 正是密码本该收录的情形。
                        // 收口在 ArchivePasswordMemory（见那里的说明：为什么必须 remember 而非 touch）。
                        ArchivePasswordMemory.rememberHit(context, hit)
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
                    if (onExtractEntryToCabinet != null) {
                        Spacer(Modifier.height(PjmSpacing.Section))
                        com.dhhxfggg.pjm.ui.component.PrimaryActionButton(
                            text = stringResource(R.string.action_extract_to_cabinet),
                            onClick = onExtractEntryToCabinet,
                        )
                    }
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
