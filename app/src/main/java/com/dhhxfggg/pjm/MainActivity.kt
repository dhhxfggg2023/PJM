package com.dhhxfggg.pjm

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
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
import com.dhhxfggg.pjm.domain.ai.gate.ToolApprovalBus
import com.dhhxfggg.pjm.domain.service.TakeoverNotifications
import com.dhhxfggg.pjm.domain.util.*
import com.dhhxfggg.pjm.ui.component.DangerConfirmButton
import com.dhhxfggg.pjm.ui.component.EnhancedPasswordInput
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmCircularProgress
import com.dhhxfggg.pjm.ui.component.PjmIconButton
import com.dhhxfggg.pjm.ui.component.PjmLinearProgress
import com.dhhxfggg.pjm.ui.component.PjmNotice
import com.dhhxfggg.pjm.ui.component.PjmNoticeHost
import com.dhhxfggg.pjm.ui.component.PjmNoticeTone
import com.dhhxfggg.pjm.ui.component.PjmToolApprovalDialog
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.component.TonalActionButton
import com.dhhxfggg.pjm.ui.component.UpdateNoticeBanner
import com.dhhxfggg.pjm.ui.navigation.AppNavHost
import com.dhhxfggg.pjm.ui.navigation.Screen
import com.dhhxfggg.pjm.ui.navigation.ShortcutRoute
import com.dhhxfggg.pjm.ui.screen.PermissionScreen
import com.dhhxfggg.pjm.ui.theme.AppTheme
import com.dhhxfggg.pjm.ui.theme.PresetAmber
import com.dhhxfggg.pjm.ui.theme.PresetBiliPink
import com.dhhxfggg.pjm.ui.theme.PresetDustyBlue
import com.dhhxfggg.pjm.ui.theme.PresetForest
import com.dhhxfggg.pjm.ui.theme.PresetLavender
import com.dhhxfggg.pjm.ui.theme.PresetRose
import com.dhhxfggg.pjm.ui.theme.PresetSage
import com.dhhxfggg.pjm.ui.viewmodel.CryptoViewModel
import com.dhhxfggg.pjm.ui.viewmodel.SettingsViewModel
import com.dhhxfggg.pjm.ui.viewmodel.TakeoverViewModel
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File

/**
 * PJM 终端控制器 - 安全与稳定性核心。
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private companion object {
        /** 权限自动引导的持久化标记所在的偏好文件 */
        const val PERMISSION_PREFS = "pjm_permission_prefs"

        /** 是否已经自动跳转过一次「所有文件访问」设置页 */
        const val KEY_PERMISSION_AUTO_PROMPTED = "auto_prompted_all_files_access"
    }

    private val settingsViewModel: SettingsViewModel by viewModels()
    private val cryptoViewModel: CryptoViewModel by viewModels()

    // 只用于「系统授权删除成功后回写接管账本」：删除发生在 Activity 侧，
    // 后台扫描引擎无从得知，账本里的 DELETE_FAILED 需要有人改回 IMPORTED。
    private val takeoverViewModel: TakeoverViewModel by viewModels()

    private var permissionsGrantedState by mutableStateOf(false)
    private var shareGatewayUris by mutableStateOf<List<Uri>?>(null)
    private var passwordRequestInfo by mutableStateOf<String?>(null)

    /** 应用内提示条（自绘，不用系统通知/Toast）：当前显示的一条 */
    private var activeNotice by mutableStateOf<PjmNotice?>(null)
    private val initialRoute = MutableStateFlow<String?>(null)
    private var isShieldActive by mutableStateOf(true)

    private var deletePendingUris by mutableStateOf<List<Uri>?>(null)

    /**
     * 点「接管删除失败」通知后待发起的系统删除请求。
     *
     * 不能在 onCreate/handleIntent 里直接 launch：那时 Activity 还没 RESUMED，
     * 发起 IntentSender 请求在部分 ROM 上会抛 IllegalStateException。
     */
    private var pendingSystemDeleteForTakeover: List<Uri>? = null

    /**
     * 「混淆」快捷方式：等 Activity 可见后弹出文件选择器（#6）。
     *
     * 不能在 handleIntent 里直接 launch：那时 Activity 还没 RESUMED。
     */
    private var pendingEncryptRequest by mutableStateOf(false)

    /** 「混淆」快捷方式用：选中的文件直接进入打包混淆流程 */
    private lateinit var encryptFileLauncher: ActivityResultLauncher<Array<String>>

    // 权限门：Android 11+ 的「所有文件访问」允许用户跳过（资源柜本身不需要它）
    private var permissionBypassed by mutableStateOf(false)
    private lateinit var permissionLauncher: ActivityResultLauncher<Array<String>>

    private var deleteCandidateUris: List<Uri>? = null // 增加候选池，防止系统/自定义弹窗冲突
    private lateinit var deleteResultLauncher: ActivityResultLauncher<IntentSenderRequest>

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        PjmLogger.i("MainActivity", "Session cold start")

        // 核心加固：默认开启安全标志
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)

        deleteResultLauncher =
            registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
                if (res.resultCode == RESULT_OK) {
                    PjmLogger.i("MainActivity", "System delete confirmed by user")
                    // 删除是在 Activity 侧走系统授权完成的，后台扫描引擎无从得知：
                    // 不回写账本的话，设置页的「N 个文件删不掉」会一直挂着到 7 天后被清理，
                    // 用户会以为刚才的删除没生效。
                    markTakeoverDeletesResolved(deleteCandidateUris.orEmpty())
                    deleteCandidateUris = null
                    deletePendingUris = null
                    AppNoticeBus.success(title = getString(R.string.toast_original_files_deleted))
                } else {
                    PjmLogger.w("MainActivity", "System delete rejected: ${res.resultCode}")
                    // 如果系统弹窗被拦截（Code 0），则从候选池激活 PJM 自定义确认框
                    if (res.resultCode == 0 && deleteCandidateUris != null) {
                        PjmLogger.i("MainActivity", "System rejection detected, falling back to PJM dialog.")
                        deletePendingUris = deleteCandidateUris
                    } else {
                        deletePendingUris = null
                    }
                    deleteCandidateUris = null
                }
            }

        encryptFileLauncher =
            registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
                pendingEncryptRequest = false
                if (uris.isEmpty()) return@registerForActivityResult
                // 混淆需要长期读权限：选择器返回的 URI 只在本次任务里有效，
                // 服务在后台读文件时可能已经拿不到 —— 先把读权限持久化。
                grantPersistableRead(uris)
                cryptoViewModel.handlePackAndEncrypt(uris)
            }

        permissionLauncher =
            registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
                checkPermissionsInternal()
            }
        checkPermissionsInternal()
        // 不在 onCreate 里直接跳系统设置页：此时 Activity 还没可见，冷启动会被设置页覆盖，
        // 部分 ROM 上表现为「白屏闪一下再跳走」，也会打乱紧随其后的 handleIntent。
        // 真正的跳转放在 onResume（见 requestMissingPermissions 的调用点）。
        handleIntent(intent)

        setContent {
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
                activeNotice =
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
                    )
                AppNoticeBus.consume(n)
            }

            LaunchedEffect(Unit) {
                // collectLatest 会在后一事件到来时取消前一事件的处理块，
                // 而该块内含 IO 计算删除候选，连续两次结果会丢前一次。改用 collect 保证逐个处理完。
                cryptoViewModel.events.collect { event ->
                    when (event) {
                        is CryptoViewModel.CryptoEvent.RequestPassword -> passwordRequestInfo = event.fileName
                        is CryptoViewModel.CryptoEvent.SavedPasswordUsed -> {
                            // 明确告知「这次没让你输密码，是软件用记住的密码解开的」。
                            // 不提示的话，加密包自己解开会让用户误判文件本来的保护状态。
                            val pattern = getString(R.string.notice_saved_password_used)
                            activeNotice =
                                PjmNotice(
                                    title = getString(R.string.notice_saved_password_title),
                                    detail = String.format(pattern, event.fileName, event.passwordLength),
                                    tone = PjmNoticeTone.Info,
                                    icon = Lucide.LockKeyholeOpen,
                                    durationMs = 4200L,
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
                                            val name = FileUtils.getFileName(this@MainActivity, uri)
                                            if (FileUtils.isPjmFile(name)) return@filter false
                                            !CryptoUtils.isPjmUri(this@MainActivity, uri)
                                        }
                                    }
                                if (nonPjmUris.isNotEmpty()) {
                                    triggerSystemDelete(nonPjmUris)
                                }
                            }
                        }
                    }
                }
            }

            // 保持屏幕常亮（任一任务进行中即常亮）
            LaunchedEffect(opState?.isActive) {
                if (opState?.isActive == true) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }

            AppTheme(settings = settings) {
                Surface(modifier = Modifier.fillMaxSize(), color = Color.Transparent) {
                    if (permissionsGrantedState || permissionBypassed) {
                        Box(modifier = Modifier.fillMaxSize()) {
                            // 终极隐私加固：当处于后台或隐私盾开启时，直接在内容层应用高强度模糊
                            Box(modifier = Modifier.fillMaxSize().blur(radius = contentBlur)) {
                                AppNavHost(
                                    startDestination = Screen.Main.route,
                                    pendingRoute = initialRoute,
                                    // 底栏页签可见性由设置页控制：隐藏的页面不占底栏位置，
                                    // 以后功能页变多时用户能自己收起来。
                                    hiddenTabIds = settings.hiddenNavTabs,
                                )
                            }

                            // 顶部全局进度卡片：核心修复——并行的多个任务各自独立显示进度条（紧凑堆叠，不产生错位）
                            Column(
                                modifier = Modifier.align(Alignment.TopCenter),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                opTasks.forEach { task ->
                                    // 不再包 AnimatedVisibility（#127）：
                                    // visible 恒为 true，进/出场动画永不触发（卡片是随 opTasks 整体增删的）。
                                    // 真正的淡入需要把可见性交给状态，而不是常量。
                                    run {
                                        GlobalProgressOverlay(
                                            progress = task.progress,
                                            message = task.message,
                                            isIndeterminate = task.isIndeterminate,
                                            stages = task.stages,
                                            onCancel = { CabinetManager.requestCancelTask(task.taskId) },
                                        )
                                    }
                                }
                            }

                            // 顶部版本更新提示：仅在无任务进度时展示，避免与进度卡重叠
                            if (opTasks.isEmpty()) {
                                UpdateNoticeBanner(modifier = Modifier.align(Alignment.TopCenter))
                            }

                            // 网关与对话框组件 (UI 分离)
                            GatewaysOverlay()

                            // 自定义删除原件确认弹窗 (当系统弹窗无法弹出时)
                            deletePendingUris?.let { uris ->
                                PjmAeroDialog(
                                    onDismissRequest = { deletePendingUris = null },
                                    title = stringResource(R.string.dialog_title_delete_original),
                                    confirmButton = {
                                        DangerConfirmButton(
                                            text = stringResource(R.string.action_confirm_delete),
                                            onClick = {
                                                val toDelete = deletePendingUris ?: emptyList()
                                                deletePendingUris = null
                                                performFinalDelete(toDelete)
                                            },
                                        )
                                    },
                                    dismissButton = {
                                        TextActionButton(
                                            text = stringResource(R.string.action_keep_original),
                                            onClick = { deletePendingUris = null },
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

                            // 终极隐私层 (覆盖所有内容)
                            if (isShieldVisible) {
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
                        }
                    } else {
                        PermissionScreen(
                            onOpenSettings = { PermissionManager.openPermissionSettings(this@MainActivity) },
                            // Android 11+ 只把「所有文件访问」当作可选能力：本地资源柜本身不需要它。
                            // Android 10 及以下是运行时权限，由 requestMissingPermissions() 直接弹系统框。
                            onSkip =
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                    { permissionBypassed = true }
                                } else {
                                    null
                                },
                        )
                    }
                }
            }
        }
    }

    /** 隐私护盾 V7：针对 Android 15 焦点震荡优化 */
    override fun onResume() {
        super.onResume()
        // 只有当真正获得焦点且处于前台时才解锁
        if (hasWindowFocus()) {
            isShieldActive = false
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            setRecentsScreenshotEnabled(true)
        }
        checkPermissionsInternal()
        // 只在**首次**自动引导：Android 11+ 没有运行时权限能解锁共享存储，
        // 唯一入口是「所有文件访问」设置页。但每次都跳会让用户每次冷启动都被弹走
        // （permissionBypassed 只在内存里，进程重启就失效）。
        // 因此用持久化标记确保只自动引导一次，之后停留在权限页由用户主动点。
        if (!PermissionManager.checkPermissions(this) && !hasAutoPromptedPermission()) {
            markAutoPromptedPermission()
            requestMissingPermissions()
        }
        // 通知里带来的「删除失败」请求在这里才真正发起：此刻 Activity 已 RESUMED，
        // 系统授权框能正常弹出（见 handleIntent 里的说明）。
        pendingSystemDeleteForTakeover?.let { uris ->
            pendingSystemDeleteForTakeover = null
            triggerSystemDelete(uris)
        }
        // 「混淆」快捷方式同理：选择器必须在 Activity 可见后才能弹（#6）。
        if (pendingEncryptRequest) {
            pendingEncryptRequest = false
            runCatching {
                encryptFileLauncher.launch(arrayOf("*/*"))
            }.onFailure {
                PjmLogger.w("MainActivity", "混淆快捷方式：无法打开文件选择器")
                AppNoticeBus.warning(title = getString(R.string.toast_share_nothing_available))
            }
        }
    }

    /** 是否已经自动引导过一次权限设置页（持久化，跨进程有效） */
    private fun hasAutoPromptedPermission(): Boolean = getSharedPreferences(PERMISSION_PREFS, MODE_PRIVATE).getBoolean(KEY_PERMISSION_AUTO_PROMPTED, false)

    private fun markAutoPromptedPermission() {
        getSharedPreferences(PERMISSION_PREFS, MODE_PRIVATE).edit().putBoolean(KEY_PERMISSION_AUTO_PROMPTED, true).apply()
    }

    override fun onPause() {
        super.onPause()
        // 核心加固：进入后台前立即激活隐私磨砂，并强制加锁
        isShieldActive = true
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)

        // 尝试触发一次视觉刷新，确保 Snapshot 抓取到的是模糊层
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            setRecentsScreenshotEnabled(false)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // 防止 Recents 界面焦点反复震荡导致标志位被清除
        // 只有在 Activity 处于 Resumed 状态且获得焦点时，才允许清除安全标志
        if (hasFocus && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
            isShieldActive = false
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else if (!hasFocus) {
            // 如果是因为弹出内部 Dialog 导致的焦点丢失，不应该显示 Shield
            // 我们通过检查是否有 Dialog 正在显示来优化 (此处简化处理，主要由 onPause 负责真正的隐私保护)
            if (lifecycle.currentState == androidx.lifecycle.Lifecycle.State.RESUMED) {
                // Activity 仍处于前台，只是失去了焦点（可能是有弹窗）
                // 此时保持 FLAG_SECURE 但不显示覆盖层以允许用户操作弹窗
                isShieldActive = false
                window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            } else {
                isShieldActive = true
                window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }

    private fun triggerSystemDelete(uris: List<Uri>) {
        // 过滤掉 PJM 自身的日志文件，防止误删调试信息
        val logAuthority = "$packageName.fileprovider"
        val filteredUris = uris.filter { it.authority != logAuthority }

        if (filteredUris.isEmpty()) {
            PjmLogger.d("MainActivity", "All URIs are internal logs, skipping delete prompt.")
            return
        }

        PjmLogger.i("MainActivity", "Triggering delete for ${filteredUris.size} URIs")
        val intentSender = FileUtils.createDeleteRequest(this, filteredUris)
        if (intentSender != null) {
            PjmLogger.d("MainActivity", "MediaStore intent generated successfully")
            deleteCandidateUris = filteredUris
            deleteResultLauncher.launch(IntentSenderRequest.Builder(intentSender).build())
        } else {
            PjmLogger.w("MainActivity", "MediaStore dialog unavailable. Showing custom delete dialog.")
            deletePendingUris = filteredUris
            deleteCandidateUris = null
        }
    }

    /**
     * 系统授权删除成功后，把接管账本里对应的 DELETE_FAILED 行改回 IMPORTED。
     *
     * 只影响已经收尾（已入库）的行：状态过滤写在 SQL 里，其它状态不会被误改。
     * 失败只记日志 —— 这只是让设置页计数尽快归零，不该因为一次 DB 异常影响用户操作。
     */
    private fun markTakeoverDeletesResolved(uris: List<Uri>) {
        if (uris.isEmpty()) return
        takeoverViewModel.markDeletesResolved(uris)
    }

    private fun performFinalDelete(uris: List<Uri>) {
        lifecycleScope.launch(Dispatchers.IO) {
            var deletedCount = 0
            // 只回写**真正删掉**的那些 uri：
            // 旧实现 deletedCount > 0 就把整批 uris 都标成已删除，
            // 一批 20 个只删成功 1 个，接管账本里 19 条 DELETE_FAILED 也会被改成 IMPORTED，
            // 设置页「N 个文件删不掉」提前归零，磁盘上却还留着文件 —— 账本在说谎（#120）。
            val deletedUris = mutableListOf<Uri>()
            uris.forEach { uri ->
                try {
                    val isDoc = android.provider.DocumentsContract.isDocumentUri(this@MainActivity, uri)
                    val ok =
                        if (isDoc) {
                            android.provider.DocumentsContract.deleteDocument(contentResolver, uri)
                        } else if (uri.scheme == "file") {
                            val path = uri.path
                            path != null && File(path).delete()
                        } else if (uri.scheme == "content") {
                            // 普通 media/content URI：让 provider 自己删（MediaStore 等允许时返回删除行数）
                            contentResolver.delete(uri, null, null) > 0
                        } else {
                            false
                        }
                    if (ok) {
                        deletedCount++
                        deletedUris.add(uri)
                    }
                } catch (e: Exception) {
                    PjmLogger.e("MainActivity", "Delete failed for $uri", e)
                }
            }
            if (deletedCount > 0) {
                // 自定义弹窗这条回退路径同样要回写账本：用户确实删掉了，
                // 设置页的「N 个文件删不掉」必须跟着归零，否则界面在说谎。
                // 只回写成功集合，失败的保持 DELETE_FAILED。
                markTakeoverDeletesResolved(deletedUris)
                withContext(Dispatchers.Main) {
                    AppNoticeBus.success(title = getString(R.string.toast_cleaned_originals, deletedCount))
                }
            } else {
                // 普通 content:// 既不是 document 也不是 file 时，旧实现什么都不做、
                // 连提示都没有，用户以为已删除。现在明确告知需要手动删除。
                withContext(Dispatchers.Main) {
                    AppNoticeBus.warning(title = getString(R.string.toast_delete_original_manual))
                }
            }
        }
    }

    @Composable
    private fun GatewaysOverlay() {
        // 应用内提示条放在最上层：它是一个覆盖层，不参与布局、不挤压底栏。
        // 放在这里而不是各个页面里，是为了让后台服务发来的提示在任何页面都能显示。
        PjmNoticeHost(
            notice = activeNotice,
            onDismiss = { activeNotice = null },
            modifier = Modifier.padding(top = 48.dp),
        )
        // AI 的操作批准卡也挂在最上层：请求可能在任何页面发起（含切走页签之后），
        // 挂在单个页面里会出现「卡在不在前台的页上」→ 用户看不到 → 超时按拒绝。
        val approval by ToolApprovalBus.pending.collectAsStateWithLifecycle()
        approval?.let { pending ->
            PjmToolApprovalDialog(
                request = pending,
                onResolve = { id, allow -> ToolApprovalBus.resolve(id = id, allow = allow) },
            )
        }
        shareGatewayUris?.let { uris ->
            ShareGatewayDialog(
                onStore = {
                    shareGatewayUris = null
                    cryptoViewModel.handleStore(uris)
                },
                onEncrypt = {
                    shareGatewayUris = null
                    cryptoViewModel.handlePackAndEncrypt(uris)
                },
                onDismiss = { shareGatewayUris = null },
            )
        }
        passwordRequestInfo?.let { name ->
            PasswordInputDialog(
                fileName = name,
                onConfirm = { pwd ->
                    passwordRequestInfo = null
                    cryptoViewModel.retryWithPassword(pwd)
                },
                // 取消只丢弃当前这个文件，并让队列把下一个待解压的加密包接着提示出来：
                // 直接清空状态会让批量分享里剩下的加密包既不解压也不报错。
                onDismiss = {
                    passwordRequestInfo = null
                    cryptoViewModel.dismissPasswordPrompt()
                },
            )
        }
    }

    @Composable
    private fun GlobalProgressOverlay(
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
    private fun StagedProgressBar(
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
    fun PasswordInputDialog(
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
    fun ShareGatewayDialog(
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

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        // 「应用接管」删除失败通知：把「已入库但原文件没删掉」的 uri 送回原来的删除确认弹窗，
        // 由用户走系统删除流程重试（后台服务自己拿不到授权弹窗，只能借前台这一步）。
        val takeoverFailedUris = intent.getStringArrayExtra(TakeoverNotifications.EXTRA_FAILED_URIS)
        if (!takeoverFailedUris.isNullOrEmpty()) {
            val all = takeoverFailedUris.mapNotNull { raw -> runCatching { Uri.parse(raw) }.getOrNull() }
            // 超出 20 个要**如实告知**（#123）：静默 take(20) 会让用户以为全部处理完了，
            // 而剩下的 uri 根本没进待删列表。
            val uris = all.take(20)
            if (all.size > uris.size) {
                PjmLogger.w("MainActivity", "接管失败通知共 ${all.size} 个，本次只处理前 ${uris.size} 个")
                AppNoticeBus.warning(
                    title = getString(R.string.toast_takeover_partial, all.size, uris.size),
                )
            }
            if (uris.isNotEmpty()) {
                PjmLogger.i("MainActivity", "接管失败通知：${uris.size} 个原文件待处理")
                // 直接走系统删除请求（用户点通知的本意就是「把这些删掉」）：
                // 之前只把 uri 塞进自定义弹窗，而弹窗最后用 contentResolver.delete 逐条删，
                // 在 Android 11+ 没有全盘访问时同样是 SecurityException —— 用户点两次还是删不掉。
                // triggerSystemDelete 会优先弹系统授权框；系统框不可用时才回退自定义弹窗。
                // 这里只登记、不立即 launch：handleIntent 在 onCreate 里跑，此时 Activity 还没
                // RESUMED，此时 launch 一个 IntentSender 在部分 ROM 上会抛 IllegalStateException；
                // 真正的发起放在 onResume（见 pendingSystemDeleteForTakeover 的消费点）。
                pendingSystemDeleteForTakeover = uris
                return
            }
        }
        // 桌面快捷方式（#6）：路由走 data URI（pjm://shortcut/<动作>）。
        // 旧实现读 getStringExtra("shortcutId")，而系统注入的是 EXTRA_SHORTCUT_ID，
        // 键名对不上 —— 快捷方式从来就只打开主界面。现在按 data URI 解析。
        when (ShortcutRoute.parse(intent.data?.toString())) {
            ShortcutRoute.ACTION_CABINET -> {
                initialRoute.value = Screen.FileViewer.createRoute(CabinetManager.CAT_OTHERS)
                return
            }
            ShortcutRoute.ACTION_ENCRYPT -> {
                // 「混淆」快捷方式：落到主界面并直接弹出混淆入口（文件选择器）。
                // 没有独立的混淆页，直接复用分享进来的同一条路径。
                initialRoute.value = Screen.Main.route
                pendingEncryptRequest = true
                return
            }
            else -> Unit
        }
        val uris =
            when (intent.action) {
                Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let { listOf(it) }
                Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                Intent.ACTION_VIEW -> intent.data?.let { listOf(it) }
                else -> null
            } ?: return
        // 核心加固：外部 Intent 是不可信输入 —— 限制数量与 scheme，避免被第三方
        // 利用 MANAGE_EXTERNAL_STORAGE 触发批量导入/填满存储（confused deputy）。
        // **先 filter 再 take（#124）**：先 take 的话，前 200 项里若混入大量非 content/file 项，
        // 后面的合法文件会被直接截断丢弃。
        val safeUris = uris.filter { it.scheme == "content" || it.scheme == "file" }.take(200)
        if (safeUris.isEmpty()) return
        // 拿持久化读权限最多是 200 次跨进程调用，原先在主线程同步跑（分享大量文件时
        // 首帧明显卡顿）。现在放到下面协程的 IO 段里、且排在判定与入库之前，保证时序不变。
        // 拆分 PJM 与其他文件：
        // - PJM 加密包（含 .pjm.N 分卷）→ 自动解密并导入，无需确认
        // - 其他文件 → 弹出选择（合并入库 / 打包加密）
        //
        // 所有判定合并到【一次】handleStore 调用。
        // 原实现先按文件名送走一批 pjm，再异步按魔数送走第二批 —— 同一次分享可能触发
        // 两次 CabinetService.startStore，而第二个会被同 taskId 的防连点直接忽略：
        // 第二批文件静默不入库，用户毫无感知。
        lifecycleScope.launch {
            val (allPjm, rest) =
                withContext(Dispatchers.IO) {
                    // 权限必须先于后面的判空/入库拿到，同一段串行代码天然有序
                    grantPersistableRead(safeUris)
                    val (namedPjm, remaining) =
                        safeUris.partition { FileUtils.isPjmFile(FileUtils.getFileName(this@MainActivity, it)) }
                    val (detectedPjm, others) =
                        remaining.partition { CryptoUtils.isPjmUri(this@MainActivity, it) }
                    (namedPjm + detectedPjm) to others
                }
            if (allPjm.isNotEmpty()) {
                AppNoticeBus.info(title = getString(R.string.toast_pjm_archive_detected))
                cryptoViewModel.handleStore(allPjm)
            }
            if (rest.isNotEmpty()) shareGatewayUris = rest
        }
    }

    /**
     * 批量拿持久化读权限（跨进程调用，放 IO 线程执行）。
     *
     * 单个 uri 失败（provider 不支持 / 授权已失效）只忽略该条，不影响其它 uri 与后续导入。
     */
    private fun grantPersistableRead(uris: List<Uri>) {
        uris.forEach { uri ->
            try {
                if (uri.authority != "$packageName.fileprovider") {
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun checkPermissionsInternal() {
        permissionsGrantedState = PermissionManager.checkPermissions(this)
    }

    /**
     * 主动请求缺失的运行时权限（核心修复）。
     * 原实现从不调用 requestPermissions：Android 7~10 上 READ/WRITE_EXTERNAL_STORAGE
     * 永远拿不到，权限页又只有一个"打开设置"按钮，等于把整个应用锁死。
     * Android 13+ 的 POST_NOTIFICATIONS 同样从未请求，前台服务进度通知因此不显示。
     */
    private fun requestMissingPermissions() {
        requestStorageAccessIfMissing()
        // 通知权限必须**独立**于存储权限处理：
        // 两者条件互斥（存储未授予时上面会提前 return），
        // 一旦写在上面的 if 后面，已授予全盘访问的设备就再也不会被请求通知权限，
        // 前台服务的进度通知因此静默不显示。
        requestNotificationPermissionIfMissing()
    }

    /** Android 11+ 引导到「所有文件访问」设置页；10 及以下弹运行时权限 */
    private fun requestStorageAccessIfMissing() {
        if (!PermissionManager.checkPermissions(this)) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                // Android 10 及以下：运行时读写权限可以弹窗申请
                permissionLauncher.launch(PermissionManager.REQUIRED_PERMISSIONS)
                return
            }
            // Android 11+：没有任何运行时权限能解锁共享存储，唯一入口是「所有文件访问」设置页。
            // 旧实现只在 SDK < R 时申请，R+ 分支只处理通知权限 —— 于是用户在没有全盘访问时
            // 一次请求都不会收到，权限页永远停在未授权状态（用户以为应用坏了）。
            // 这里必须主动把用户送到那个设置页。
            PermissionManager.openPermissionSettings(this)
        }
    }

    /** Android 13+ 的通知权限：被拒时前台服务的进度通知不可见，必须单独申请一次 */
    private fun requestNotificationPermissionIfMissing() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            permissionLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
        }
    }
}

/**
 * 删除原件确认弹窗中的单行条目：缩略图 + 文件名 + 大小。
 * 与"清理重复文件"对话框条目风格一致（可滚动列表，数量多时也能查看全部）。
 */
@Composable
private fun DeleteCandidateRow(
    context: android.content.Context,
    uri: Uri,
) {
    // getFileName / getFileSize 都是 ContentResolver query（跨进程调用），
    // 原先在组合期同步跑 —— 一次弹 200 行的删除确认会把首帧卡住。
    // 改为 remember(uri) + IO 异步补齐：先用 uri 末段兜底，拿到真实名字/大小再刷新。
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
    // 复用 FileUtils 的判定（#125）：这里原来硬编码了一份视频扩展名列表，
    // 与 FileUtils.VIDEO_EXT 不同步（漏 m4v/3gp/ts 等），同一文件两处判定不同。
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
