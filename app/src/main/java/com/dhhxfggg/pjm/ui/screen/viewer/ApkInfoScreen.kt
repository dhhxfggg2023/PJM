package com.dhhxfggg.pjm.ui.screen.viewer

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.Package
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.ui.component.PjmCircularProgress
import com.dhhxfggg.pjm.ui.component.PjmDivider
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.screen.ViewerTopBar
import com.dhhxfggg.pjm.ui.theme.AppShapes
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.Locale

/** 应用图标显示边长。 */
private val APP_ICON_SIZE = 64.dp

/** 正文顶部让出浮层顶栏的高度（顶栏自身还带 statusBarsPadding）。 */
private val TOP_BAR_OFFSET = 56.dp

/** 压在纯黑上的次要信息色。 */
private val SECONDARY_TEXT = Color.White.copy(alpha = 0.65f)

/**
 * 安装包信息页：解析资源柜里的 APK，展示包名、版本、权限与签名，并提供安装入口。
 *
 * 本页只解析、不安装：安装入口最终交给系统安装器，本页不参与包校验。
 * 解析失败（不是合法 APK、文件损坏、包管理器拒绝）时只给一句说明与
 * 「用系统应用打开」，不假装能读。
 *
 * @param file 待解析的安装包
 * @param title 顶栏标题，通常是资源柜里的显示名
 * @param onBack 返回上一页
 */
@Composable
internal fun ApkInfoScreen(
    file: File,
    title: String,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    // 解析要读安装包的清单与资源，必须离开组合线程；以路径为 key，
    // 同一个文件在重组之间只解析一次。
    val state by
        produceState<ApkParseState>(ApkParseState.Loading, context, file.absolutePath) {
            value = withContext(Dispatchers.IO) { readApkState(context, file) }
        }
    // 安装与兜底共用同一个系统意图：APK 由 FileProvider 以安装器 MIME 类型交出，
    // 应用内不再自己调 PackageInstaller。
    val openWithSystemApp: () -> Unit = { FileUtils.openFileWithSystemApp(context, file) }
    // 标题为空时顶栏只剩一个返回箭头，用户看不出这是哪一页；补一句页面名。
    val fallbackTitle = stringResource(R.string.apk_info_title)

    Box(modifier = Modifier.fillMaxSize()) {
        when (val current = state) {
            ApkParseState.Loading -> ApkLoading()
            ApkParseState.Failed -> ApkParseFailed(onOpenWithSystemApp = openWithSystemApp)
            is ApkParseState.Parsed -> ApkContent(info = current.info, onInstall = openWithSystemApp)
        }
        ViewerTopBar(
            title = title.ifBlank { fallbackTitle },
            onBack = onBack,
            modifier = Modifier.align(Alignment.TopCenter),
        )
    }
}

/**
 * 解析状态：加载中 / 解析失败 / 解析成功。
 *
 * 用密封接口而不是「可空结果 + 布尔标记」：三种状态互斥，
 * 不留下「既没在加载、也没失败、但也没有数据」这种要靠约定维持的空洞分支。
 */
private sealed interface ApkParseState {
    /** 解析进行中 */
    data object Loading : ApkParseState

    /** 不是合法 APK 或文件已损坏 */
    data object Failed : ApkParseState

    /** 解析成功 */
    class Parsed(
        val info: ApkArchiveInfo,
    ) : ApkParseState
}

/**
 * 从安装包里读出来的信息。
 *
 * 图标保留 [Drawable]：位图转换放在组合期由 remember 做一次，
 * 而 loadIcon 本身（读 APK 资源）留在 IO 线程。
 */
private class ApkArchiveInfo(
    val label: String,
    val icon: Drawable?,
    val packageName: String,
    val versionName: String?,
    val versionCode: Long,
    val fileBytes: Long,
    val minSdk: Int,
    val targetSdk: Int,
    val isSystem: Boolean,
    val isDebuggable: Boolean,
    val signatures: List<String>,
    val permissions: List<String>,
)

/**
 * 解析安装包；任何失败都归到 [ApkParseState.Failed]。
 *
 * 不区分「不是 APK」与「文件损坏」：对用户来说两者的下一步相同，
 * 细分只会多出一句没人看得懂的措辞。
 */
private fun readApkState(
    context: Context,
    file: File,
): ApkParseState =
    runCatching { readArchiveInfo(context, file) }
        .getOrNull()
        ?.let { info -> ApkParseState.Parsed(info) }
        ?: ApkParseState.Failed

/** 读取安装包清单；包管理器解析不出有效 APK 时返回 null。 */
private fun readArchiveInfo(
    context: Context,
    file: File,
): ApkArchiveInfo? {
    val packageManager = context.packageManager
    val archive =
        runCatching { packageManager.getPackageArchiveInfo(file.absolutePath, archiveFlags()) }
            .getOrNull() ?: return null
    val appInfo = archive.applicationInfo ?: return null
    // loadLabel / loadIcon 是按 sourceDir 去读包资源的：安装包还没安装，
    // 不把路径写回这两处时它们查的是「已安装的同名包」，
    // 查不到就退化成包名与默认图标。
    appInfo.sourceDir = file.absolutePath
    appInfo.publicSourceDir = file.absolutePath
    val label =
        runCatching { appInfo.loadLabel(packageManager).toString() }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: archive.packageName
    return ApkArchiveInfo(
        label = label,
        icon = runCatching { appInfo.loadIcon(packageManager) }.getOrNull(),
        packageName = archive.packageName,
        versionName = archive.versionName,
        versionCode = versionCodeOf(archive),
        fileBytes = file.length(),
        minSdk = appInfo.minSdkVersion,
        targetSdk = appInfo.targetSdkVersion,
        isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
        isDebuggable = (appInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0,
        signatures = signerSha256(archive),
        permissions = archive.requestedPermissions?.toList().orEmpty(),
    )
}

/** 解析安装包需要的字段：权限表与签名证书。 */
private fun archiveFlags(): Int =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        PackageManager.GET_PERMISSIONS or PackageManager.GET_SIGNING_CERTIFICATES
    } else {
        @Suppress("DEPRECATION")
        PackageManager.GET_PERMISSIONS or PackageManager.GET_SIGNATURES
    }

/** versionCode 在 API 28 起是 long；更低版本只有已废弃的 int 字段。 */
@Suppress("DEPRECATION")
private fun versionCodeOf(archive: PackageInfo): Long =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        archive.longVersionCode
    } else {
        archive.versionCode.toLong()
    }

/**
 * 当前签名证书的 SHA-256；多签名包逐个列出。
 *
 * API 28 起签名信息在 [PackageInfo.signingInfo] 里（支持密钥轮换与多签名），
 * 更低版本只有已废弃的 `signatures` 字段。
 */
@Suppress("DEPRECATION")
private fun signerSha256(archive: PackageInfo): List<String> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        archive.signingInfo
            ?.apkContentsSigners
            ?.map(::sha256Hex)
            .orEmpty()
    } else {
        archive.signatures?.map(::sha256Hex).orEmpty()
    }

/** 证书字节的 SHA-256，每个字节转成两位小写十六进制。 */
private fun sha256Hex(signature: Signature): String =
    MessageDigest
        .getInstance("SHA-256")
        .digest(signature.toByteArray())
        .joinToString(separator = "") { byte -> "%02x".format(Locale.US, byte.toInt() and 0xFF) }

@Composable
private fun ApkLoading() {
    Column(
        modifier = Modifier.fillMaxSize().statusBarsPadding().padding(top = TOP_BAR_OFFSET),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        PjmCircularProgress(color = Color.White)
        Spacer(Modifier.height(PjmSpacing.Normal))
        Text(
            text = stringResource(R.string.apk_info_loading),
            color = SECONDARY_TEXT,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun ApkParseFailed(onOpenWithSystemApp: () -> Unit) {
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .padding(top = TOP_BAR_OFFSET)
                .padding(horizontal = PjmSpacing.ScreenGutter),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = stringResource(R.string.apk_info_parse_failed),
            color = Color.White,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(PjmSpacing.Tight))
        Text(
            text = stringResource(R.string.apk_info_parse_failed_hint),
            color = SECONDARY_TEXT,
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(PjmSpacing.Section))
        // 解析失败时这是唯一能继续的动作，走主操作档。
        PrimaryActionButton(
            text = stringResource(R.string.action_open_with_system),
            onClick = onOpenWithSystemApp,
        )
    }
}

@Composable
private fun ApkContent(
    info: ApkArchiveInfo,
    onInstall: () -> Unit,
) {
    // toBitmap 会把 Drawable 重新画进位图：交给 remember 保证每次打开只画一次。
    // 解码尺寸按当前密度换算成像素，否则高密度屏上图标会被放大糊掉。
    val density = LocalDensity.current
    val icon =
        remember(info.icon, density) {
            val pixels = with(density) { APP_ICON_SIZE.roundToPx() }
            info.icon
                ?.toBitmap(pixels, pixels, Bitmap.Config.ARGB_8888)
                ?.asImageBitmap()
        }
    val unknown = stringResource(R.string.apk_info_unknown)
    val versionName = info.versionName?.takeIf { it.isNotBlank() } ?: unknown
    // 多签名包逐个列出；没有证书时给一句说明而不是留空。
    val signatureText =
        if (info.signatures.isEmpty()) {
            stringResource(R.string.apk_info_signature_none)
        } else {
            info.signatures.joinToString("\n")
        }

    Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
        // 滚动区占据按钮之外的全部高度：按钮不压在内容上，最后一条权限也一定能滚出来。
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(top = TOP_BAR_OFFSET)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = PjmSpacing.ScreenGutter),
        ) {
            ApkHeader(info = info, icon = icon)
            Spacer(Modifier.height(PjmSpacing.Section))
            PjmDivider()
            Spacer(Modifier.height(PjmSpacing.Section))
            ApkInfoRow(
                label = stringResource(R.string.apk_info_package),
                value = info.packageName,
                monospace = true,
            )
            ApkInfoRow(
                label = stringResource(R.string.apk_info_version_label),
                value = stringResource(R.string.apk_info_version, versionName, info.versionCode),
            )
            ApkInfoRow(
                label = stringResource(R.string.apk_info_size),
                value = FileUtils.formatFileSize(info.fileBytes),
            )
            ApkInfoRow(
                label = stringResource(R.string.apk_info_min_sdk),
                value = info.minSdk.takeIf { it > 0 }?.let { sdkValue(it) } ?: unknown,
            )
            ApkInfoRow(
                label = stringResource(R.string.apk_info_target_sdk),
                value = info.targetSdk.takeIf { it > 0 }?.let { sdkValue(it) } ?: unknown,
            )
            ApkInfoRow(
                label = stringResource(R.string.apk_info_signature),
                value = signatureText,
                monospace = true,
            )
            Spacer(Modifier.height(PjmSpacing.Section))
            PjmDivider()
            Spacer(Modifier.height(PjmSpacing.Section))
            ApkPermissions(permissions = info.permissions)
        }
        ApkInstallBar(onInstall = onInstall)
    }
}

@Composable
private fun ApkHeader(
    info: ApkArchiveInfo,
    icon: ImageBitmap?,
) {
    val systemTag = stringResource(R.string.apk_info_system_app)
    val debuggableTag = stringResource(R.string.apk_info_debuggable)
    val tags =
        listOfNotNull(
            systemTag.takeIf { info.isSystem },
            debuggableTag.takeIf { info.isDebuggable },
        )
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) {
            Image(
                bitmap = icon,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.size(APP_ICON_SIZE).clip(AppShapes.iconBox),
            )
        } else {
            ApkIconPlaceholder()
        }
        Spacer(Modifier.width(PjmSpacing.Normal))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = info.label,
                color = Color.White,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (tags.isNotEmpty()) {
                Text(
                    text = tags.joinToString(" · "),
                    color = SECONDARY_TEXT,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }
}

/** 读不到图标时的同尺寸占位，避免标题行随图标有无而跳动。 */
@Composable
private fun ApkIconPlaceholder() {
    Box(
        modifier =
            Modifier
                .size(APP_ICON_SIZE)
                .clip(AppShapes.iconBox)
                .background(Color.White.copy(alpha = 0.08f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Lucide.Package,
            contentDescription = null,
            tint = SECONDARY_TEXT,
            modifier = Modifier.size(APP_ICON_SIZE / 2),
        )
    }
}

/** 系统版本号带上 API 前缀：裸数字看不出它是「系统版本」而不是「版本号」。 */
@Composable
private fun sdkValue(api: Int): String = stringResource(R.string.apk_info_sdk_value, api)

/** 一行信息：标签在上、值在下。值可能很长（包名、指纹），所以不并排放。 */
@Composable
private fun ApkInfoRow(
    label: String,
    value: String,
    monospace: Boolean = false,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = PjmSpacing.Tight)) {
        Text(
            text = label,
            color = SECONDARY_TEXT,
            style = MaterialTheme.typography.labelMedium,
        )
        Text(
            text = value,
            color = Color.White,
            style = MaterialTheme.typography.bodyMedium,
            fontFamily = if (monospace) FontFamily.Monospace else null,
        )
    }
}

@Composable
private fun ApkPermissions(permissions: List<String>) {
    Text(
        text = stringResource(R.string.apk_info_permissions, permissions.size),
        color = Color.White,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
    )
    Spacer(Modifier.height(PjmSpacing.Tight))
    if (permissions.isEmpty()) {
        Text(
            text = stringResource(R.string.apk_info_permissions_none),
            color = SECONDARY_TEXT,
            style = MaterialTheme.typography.bodySmall,
        )
    } else {
        // 权限可能几十条：整页已经是 verticalScroll，这里直接铺开即可。
        // 不再套一层同向的 LazyColumn —— 同向嵌套滚动会互抢手势。
        permissions.forEach { permission ->
            Text(
                text = permission,
                color = Color.White,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
            )
        }
    }
}

@Composable
private fun ApkInstallBar(onInstall: () -> Unit) {
    // 底部固定条：内容区滚动时按钮始终可见，不需要用户滚到底才能安装。
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = PjmSpacing.ScreenGutter)
                .padding(vertical = PjmSpacing.Normal),
    ) {
        // 本页唯一的安装入口，走主操作档。
        PrimaryActionButton(
            text = stringResource(R.string.apk_info_install),
            onClick = onInstall,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
