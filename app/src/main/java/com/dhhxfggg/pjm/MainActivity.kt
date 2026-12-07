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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.domain.util.PermissionManager
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.ui.component.PjmNotice
import com.dhhxfggg.pjm.ui.viewmodel.CryptoViewModel
import com.dhhxfggg.pjm.ui.viewmodel.SettingsViewModel
import com.dhhxfggg.pjm.ui.viewmodel.TakeoverViewModel
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * PJM 终端控制器 - 安全与稳定性核心。
 *
 * 这里只放 Activity 必须自己做的事：生命周期与隐私盾（FLAG_SECURE）、权限门、
 * 系统删除授权 launcher、外部 Intent 的入口，以及 `setContent` 的入口。
 * 具体实现见：
 * - 界面装配：`MainActivityRoot.kt`
 * - 浮层与对话框：`ui/component/MainOverlays.kt`
 * - 外部 Intent 解析：`MainActivityIntentHandler.kt`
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

    /**
     * 外部 Intent 的解析器：只做解析与分发，界面状态仍由本类持有，
     * 状态写入通过回调完成（避免出现第二个状态源）。
     */
    private val intentHandler by lazy {
        MainActivityIntentHandler(
            activity = this,
            onSystemDeleteRequested = { pendingSystemDeleteForTakeover = it },
            onInitialRoute = { initialRoute.value = it },
            onEncryptRequested = { pendingEncryptRequest = true },
            onShareUris = { shareGatewayUris = it },
            onPjmArchives = { cryptoViewModel.handleStore(it) },
        )
    }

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
        intentHandler.handleIntent(intent)

        setContent {
            MainActivityRoot(
                settingsViewModel = settingsViewModel,
                cryptoViewModel = cryptoViewModel,
                initialRoute = initialRoute,
                permissionsGranted = permissionsGrantedState,
                permissionBypassed = permissionBypassed,
                isShieldActive = isShieldActive,
                notice = activeNotice,
                shareUris = shareGatewayUris,
                passwordFileName = passwordRequestInfo,
                deletePendingUris = deletePendingUris,
                onShowNotice = { activeNotice = it },
                onDismissNotice = { activeNotice = null },
                onDismissShare = { shareGatewayUris = null },
                onDismissPassword = { passwordRequestInfo = null },
                onDismissDeleteDialog = { deletePendingUris = null },
                onConfirmDelete = { toDelete ->
                    deletePendingUris = null
                    performFinalDelete(toDelete)
                },
                onRequestPassword = { passwordRequestInfo = it },
                onDeleteUris = { triggerSystemDelete(it) },
                onKeepScreenOn = { keep ->
                    if (keep) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    }
                },
                onOpenPermissionSettings = { PermissionManager.openPermissionSettings(this) },
                onSkipPermission = { permissionBypassed = true },
            )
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

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intentHandler.handleIntent(intent)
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
