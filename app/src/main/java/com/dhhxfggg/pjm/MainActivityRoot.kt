package com.dhhxfggg.pjm

import android.net.Uri
import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composables.icons.lucide.LockKeyholeOpen
import com.composables.icons.lucide.Lucide
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.util.AppLocale
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.CryptoUtils
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.ui.component.DeleteOriginalConfirmDialog
import com.dhhxfggg.pjm.ui.component.GatewaysOverlay
import com.dhhxfggg.pjm.ui.component.GlobalProgressHost
import com.dhhxfggg.pjm.ui.component.PjmNotice
import com.dhhxfggg.pjm.ui.component.PjmNoticeTone
import com.dhhxfggg.pjm.ui.component.PrivacyShieldOverlay
import com.dhhxfggg.pjm.ui.navigation.AppNavHost
import com.dhhxfggg.pjm.ui.navigation.Screen
import com.dhhxfggg.pjm.ui.screen.PermissionScreen
import com.dhhxfggg.pjm.ui.theme.AppTheme
import com.dhhxfggg.pjm.ui.viewmodel.CryptoViewModel
import com.dhhxfggg.pjm.ui.viewmodel.SettingsViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

/**
 * `MainActivity` 的 `setContent` 装配层：主题、隐私盾、导航宿主与全局浮层的组合顺序。
 *
 * 从 [MainActivity] 抽出来的原因只有一条：让 Activity 文件只保留生命周期、权限与
 * 授权 launcher。这里的每一行都是**纯组合**，不碰 Activity 生命周期。
 *
 * ### 状态归属
 * 所有 `mutableStateOf` 仍由 [MainActivity] 持有，本文件只读参数、只回调，
 * 不 `remember` 任何跨切面的状态 —— 否则会出现第二个状态源，浮层与内容层不再
 * 共享同一次失效。`SettingsViewModel` / `CryptoViewModel` 是 Activity 的
 * `by viewModels()` 实例，直接传入而不是在组合里重新获取，保证与 Activity 同源。
 */
@Composable
internal fun MainActivityRoot(
    settingsViewModel: SettingsViewModel,
    cryptoViewModel: CryptoViewModel,
    initialRoute: StateFlow<String?>,
    /** 一次性导航事件被处理之后清空它（见 [AppNavHost] 的 onPendingRouteConsumed） */
    onInitialRouteConsumed: () -> Unit,
    permissionsGranted: Boolean,
    permissionBypassed: Boolean,
    isShieldActive: Boolean,
    notice: PjmNotice?,
    shareUris: List<Uri>?,
    passwordFileName: String?,
    deletePendingUris: List<Uri>?,
    onShowNotice: (PjmNotice) -> Unit,
    onDismissNotice: () -> Unit,
    onDismissShare: () -> Unit,
    onDismissPassword: () -> Unit,
    onDismissDeleteDialog: () -> Unit,
    onConfirmDelete: (List<Uri>) -> Unit,
    onRequestPassword: (String) -> Unit,
    onDeleteUris: (List<Uri>) -> Unit,
    onKeepScreenOn: (Boolean) -> Unit,
    onOpenPermissionSettings: () -> Unit,
    onSkipPermission: () -> Unit,
) {
    val uiState by settingsViewModel.uiState.collectAsStateWithLifecycle()
    val settings = uiState.settings
    // 多任务进度模型 —— 并行的后台任务各自独立进度条
    val activeTasks by CabinetManager.activeTasks.collectAsStateWithLifecycle()
    // 同一时间只显示一条进度：多个任务叠三根进度条既挤又互相遮挡
    val activeList = activeTasks.filter { it.isActive }
    val opTasks = activeList.take(1)
    val opState = opTasks.firstOrNull()

    // 实时同步全局焦点
    val isShieldVisible = isShieldActive

    // 后台/隐私盾开启时对内容层做高强度磨砂。
    // 不做 0→80dp 的过渡动画：blur 的半径每帧变化都要重绘整棵内容树，
    // 而这个遮罩只需要「盖住或撤掉」两种状态，直接切换既省帧也不会闪。
    val contentBlur = if (isShieldVisible) 80.dp else 0.dp

    // 回调可能随重组更新（Activity 每帧新建 lambda）；协程里读最新值用 rememberUpdatedState，
    // 避免把回调塞进 LaunchedEffect 的 key 导致「回调一变就重启事件流」。
    val showNotice by rememberUpdatedState(onShowNotice)
    val requestPassword by rememberUpdatedState(onRequestPassword)
    val deleteUris by rememberUpdatedState(onDeleteUris)
    val context = LocalContext.current

    // 文案在**组合期**取好，不在协程里用 context.getString 现读：
    // 后者拿的是创建时的 Configuration，切换语言/字体后不会跟着变（lint 的
    // LocalContextGetResourceValueCall 就是在报这个）。stringResource 会随配置重组，
    // 而且这里本来就该按 Compose 的方式取资源。
    val savedPasswordPattern = stringResource(R.string.notice_saved_password_used)
    val savedPasswordTitle = stringResource(R.string.notice_saved_password_title)

    // 后台服务（接管扫描等）投递的应用内提示：界面不在前台时投递的也会在
    // 恢复后显示，因为 AppNoticeBus 持有当前值而不是一次性事件。
    val busNotice by AppNoticeBus.current.collectAsStateWithLifecycle()
    LaunchedEffect(busNotice) {
        val n = busNotice ?: return@LaunchedEffect
        // 过期提示直接丢弃：后台凌晨投递的「接管受限」不该在用户第二天
        // 打开 App 时原样弹出（#93）。
        if (AppNoticeBus.isExpired(n)) {
            AppNoticeBus.consume(n)
            return@LaunchedEffect
        }
        // 删除失败提示带真实 URI 列表：自动进入重试流程（点通知的本意就是「重试删除」），
        // 直接走系统删除授权，不塞进自定义弹窗 —— content:// 在 Android 11+ 仍需系统授权。
        if (n.failedUris.isNotEmpty()) {
            val retryUris =
                n.failedUris.mapNotNull { raw -> runCatching { Uri.parse(raw) }.getOrNull() }
            if (retryUris.isNotEmpty()) deleteUris(retryUris)
        }
        showNotice(
            PjmNotice(
                title = n.title,
                detail = n.detail,
                tone =
                    when (n.tone) {
                        AppNoticeBus.Tone.Info -> PjmNoticeTone.Info
                        AppNoticeBus.Tone.Success -> PjmNoticeTone.Success
                        AppNoticeBus.Tone.Warning -> PjmNoticeTone.Warning
                    },
                durationMs = n.durationMs,
            ),
        )
        AppNoticeBus.consume(n)
    }

    LaunchedEffect(Unit) {
        // collectLatest 会在后一事件到来时取消前一事件的处理块，
        // 而该块内含 IO 计算删除候选，连续两次结果会丢前一次。改用 collect 保证逐个处理完。
        cryptoViewModel.events.collect { event ->
            when (event) {
                is CryptoViewModel.CryptoEvent.RequestPassword -> requestPassword(event.fileName)
                is CryptoViewModel.CryptoEvent.SavedPasswordUsed -> {
                    // 明确告知「这次没让你输密码，是软件用记住的密码解开的」。
                    // 不提示的话，加密包自己解开会让用户误判文件本来的保护状态。
                    val pattern = savedPasswordPattern
                    showNotice(
                        PjmNotice(
                            title = savedPasswordTitle,
                            detail = String.format(pattern, event.fileName, event.passwordLength),
                            tone = PjmNoticeTone.Info,
                            icon = Lucide.LockKeyholeOpen,
                            durationMs = AppNoticeBus.WARNING_DURATION_MS,
                        ),
                    )
                }
                is CryptoViewModel.CryptoEvent.RequestDeletePermission -> {
                    // 直接从 ViewModel 获取最新设置，不再信任闭包捕获的 stale 值
                    val currentSettings = settingsViewModel.uiState.value.settings
                    PjmLogger.i(
                        "MainActivity",
                        "Caught RequestDeletePermission. Auto-delete: ${currentSettings.autoDeleteOriginal}",
                    )
                    if (currentSettings.autoDeleteOriginal && event.uris.isNotEmpty()) {
                        // 需求变更：pjm 加密容器不是原始资源（是加密文件），
                        // 分享入库后【不参与】"是否删除原件"的询问/删除逻辑。
                        // 分享器常改名/丢后缀，仅靠文件名不可靠；名字不像 pjm 的候选再做内容级魔数兜底，
                        // 确保解密入库的 pjm 源文件永远不会进入删除候选（与 IngestionEngine 的判定一致）。
                        val nonPjmUris =
                            withContext(Dispatchers.IO) {
                                event.uris.filter { uri ->
                                    val name = FileUtils.getFileName(context, uri)
                                    if (FileUtils.isPjmFile(name)) return@filter false
                                    !CryptoUtils.isPjmUri(context, uri)
                                }
                            }
                        if (nonPjmUris.isNotEmpty()) {
                            deleteUris(nonPjmUris)
                        }
                    }
                }
            }
        }
    }

    // 保持屏幕常亮（任一任务进行中即常亮）
    LaunchedEffect(opState?.isActive) {
        onKeepScreenOn(opState?.isActive == true)
    }

    // API 33+ 把应用语言写进系统 LocaleManager：系统自动持久化并重建 Activity 使配置生效。
    // 低版本由 AppTheme 的 LocalContext 包装处理，这里不做事。
    // 必须等设置加载完（isInitialized）再写：否则首帧的默认值 "system" 会先把用户在系统里
    // 选好的应用语言清空，读到真实值后再设回去，表现为启动时 locale 抖动一次。
    LaunchedEffect(uiState.isInitialized, settings.appLanguage) {
        if (!uiState.isInitialized) return@LaunchedEffect
        AppLocale.applyToSystem(context, settings.appLanguage)
    }

    AppTheme(settings = settings) {
        // 根 Surface 保持透明：壁纸/主题由各页面自己铺底。
        //
        // 隐私盾相关：FLAG_SECURE 现在**只在后台**由 MainActivity 加（最近任务快照保护），
        // 前台会清掉 —— 所以前台截图、投屏、弹窗背景都正常。
        // 后台时内容层还会再做一层高斯模糊（见下方 contentBlur），双保险。
        Surface(modifier = Modifier.fillMaxSize(), color = Color.Transparent) {
            if (permissionsGranted || permissionBypassed) {
                Box(modifier = Modifier.fillMaxSize()) {
                    // 终极隐私加固：当处于后台或隐私盾开启时，直接在内容层应用高强度模糊
                    Box(modifier = Modifier.fillMaxSize().blur(radius = contentBlur)) {
                        AppNavHost(
                            startDestination = Screen.Main.route,
                            pendingRoute = initialRoute,
                            // 一次性导航事件**必须**被消费掉：StateFlow 对相同值不发新值，
                            // 不清空的话第二次用同一个快捷方式 / 分享进来，
                            // `LaunchedEffect(pending)` 不会重启，界面停在原地不动。
                            onPendingRouteConsumed = onInitialRouteConsumed,
                            // 底栏页签可见性由设置页控制：隐藏的页面不占底栏位置，
                            // 以后功能页变多时用户能自己收起来。
                            hiddenTabIds = settings.hiddenNavTabs,
                        )
                    }

                    // 顶部全局进度卡片（并行的多个任务各自独立显示进度条）
                    GlobalProgressHost(tasks = opTasks)

                    // 网关与对话框组件 (UI 分离)
                    GatewaysOverlay(
                        cryptoViewModel = cryptoViewModel,
                        notice = notice,
                        onDismissNotice = onDismissNotice,
                        shareUris = shareUris,
                        onDismissShare = onDismissShare,
                        passwordFileName = passwordFileName,
                        onDismissPassword = onDismissPassword,
                    )

                    // 自定义删除原件确认弹窗 (当系统弹窗无法弹出时)
                    deletePendingUris?.let { uris ->
                        DeleteOriginalConfirmDialog(
                            uris = uris,
                            onDismiss = onDismissDeleteDialog,
                            onConfirm = onConfirmDelete,
                        )
                    }

                    // 终极隐私层 (覆盖所有内容)
                    if (isShieldVisible) {
                        PrivacyShieldOverlay()
                    }
                }
            } else {
                PermissionScreen(
                    onOpenSettings = onOpenPermissionSettings,
                    // Android 11+ 只把「所有文件访问」当作可选能力：本地资源柜本身不需要它。
                    // Android 10 及以下是运行时权限，由 requestMissingPermissions() 直接弹系统框。
                    onSkip =
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            onSkipPermission
                        } else {
                            null
                        },
                )
            }
        }
    }
}
