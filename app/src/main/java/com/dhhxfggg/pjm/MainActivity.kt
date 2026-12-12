package com.dhhxfggg.pjm

import android.content.Intent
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
import androidx.lifecycle.lifecycleScope
import com.dhhxfggg.pjm.domain.service.SystemDeleteWriteback
import com.dhhxfggg.pjm.domain.service.TakeoverNotifications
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
 * 这里只放 Activity 必须自己做的事：生命周期与隐私盾（后台时屏蔽最近任务快照）、权限门、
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
        // 边到边：状态栏那一条由各页面自己用 statusBarsPadding 让位。
        //
        // 键盘不靠窗口缩放处理：边到边之后 `windowSoftInputMode=adjustResize` 不再
        // 收缩窗口（键盘弹起时窗口仍是全高），IME 高度只剩 Compose 的
        // imePadding 一条路可走。因此 IME 那一段**只在聊天页消费一次**，
        // 别处不再叠加任何键盘留白 —— 同一段高度被消费两次，
        // 就会在输入框和键盘之间留下一条白带。
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        PjmLogger.i("MainActivity", "Session cold start")

        // 这里**不加** FLAG_SECURE。
        //
        // 隐私要求只有一条：应用在后台时，「最近任务」里的那张快照不能露出柜内内容。
        // 那个需求由 onPause 里加标志满足 —— 快照是在 Activity 暂停之后才抓的。
        //
        // 在前台保持这个标志没有意义：它保护的是后台那张快照，加早了只会让前台
        // 也截不了图。它也没有可靠的清除时机 —— onResume 时窗口未必已拿到焦点，
        // onWindowFocusChanged 的「失去焦点」分支（弹窗、输入法都会触发）还会把它重新加上。
        // 所以标志只在 onPause 写，不在 onCreate 预置。

        deleteResultLauncher =
            registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
                if (res.resultCode == RESULT_OK) {
                    PjmLogger.i("MainActivity", "System delete confirmed by user")
                    // RESULT_OK 只表示用户批准了请求，不代表每个候选都被删：
                    // 系统对话框允许逐项取消勾选，而结果 Intent 不携带逐项删除列表。
                    // 回调送达时删除已完成，所以回查存在性才知道真正删了哪些（A-5）。
                    val candidates = deleteCandidateUris.orEmpty()
                    val appContext = applicationContext
                    lifecycleScope.launch(Dispatchers.IO) {
                        val partition =
                            SystemDeleteWriteback.partition(candidates.map { it.toString() }) { uri ->
                                FileUtils.uriStillExists(appContext, Uri.parse(uri))
                            }
                        val deletedUris = partition.deleted.mapNotNull { runCatching { Uri.parse(it) }.getOrNull() }
                        val remainingUris = partition.remaining.mapNotNull { runCatching { Uri.parse(it) }.getOrNull() }
                        if (deletedUris.isNotEmpty()) markTakeoverDeletesResolved(deletedUris)
                        if (remainingUris.isNotEmpty()) {
                            // 未删掉的保持 DELETE_FAILED，并给一条可点开重试的失败提示（A-4）
                            TakeoverNotifications.notifyDeleteFailures(appContext, remainingUris)
                        }
                        withContext(Dispatchers.Main) {
                            when {
                                remainingUris.isEmpty() ->
                                    AppNoticeBus.success(title = getString(R.string.toast_original_files_deleted))
                                deletedUris.isEmpty() ->
                                    AppNoticeBus.warning(title = getString(R.string.toast_delete_original_manual))
                                else ->
                                    AppNoticeBus.warning(
                                        title = getString(R.string.toast_takeover_partial, candidates.size, deletedUris.size),
                                    )
                            }
                        }
                    }
                    deleteCandidateUris = null
                    deletePendingUris = null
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
                onInitialRouteConsumed = { initialRoute.value = null },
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

    /**
     * 回到前台：撤掉隐私盾与后台快照屏蔽。
     *
     * ### 为什么这里要**清** FLAG_SECURE
     * 用户的要求只有一条：应用在后台时，「最近任务」里那张快照不能露出柜内内容。
     * 前台不需要这层保护 —— 用户自己正看着屏幕，而且前台还留着标志的话，
     * 系统截图、录屏、投屏全都是黑屏，用户会以为应用坏了（这一条被反复报过）。
     *
     * 标志的生命周期因此是「onPause 加、onResume 清」，只覆盖应用不可见的那段时间。
     */
    override fun onResume() {
        super.onResume()
        isShieldActive = false
        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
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

    /**
     * 离开前台：立刻屏蔽「最近任务」快照。
     *
     * ### 两个机制都要
     * - `FLAG_SECURE`：从 Android 5.0 起有效，让系统在抓任务快照时把本窗口画成黑块。
     *   这是所有版本都能用的那一层。
     * - `setRecentsScreenshotEnabled(false)`：Android 13 起提供的正式接口，
     *   让最近任务里显示应用图标占位而不是快照。低版本没有这个 API，所以不能只靠它。
     *
     * 两者叠加时以更严格的为准，不会互相抵消。
     *
     * ### 为什么在 onPause 而不是 onStop
     * 快照是在 Activity 失去前台可见性之后抓的。onStop 之前系统就可能已经截过图，
     * 所以必须在**暂停那一刻**就加上。
     */
    override fun onPause() {
        super.onPause()
        isShieldActive = true
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            setRecentsScreenshotEnabled(false)
        }
    }

    // onWindowFocusChanged 里**不**动 FLAG_SECURE。
    //
    // 焦点变化不是合适的写入时机：弹窗、输入法、系统授权框都会让 Activity 短暂失焦，
    // 在这里加标志只要用户开过一次对话框，前台就再也截不了图；
    // 加减还会随焦点来回抖动。
    // 标志只由 onPause / onResume 这一对生命周期回调管理，没有第三个写入点。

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

    /**
     * 兜底删除：系统对话框不可用时由自定义弹窗触发。
     *
     * 跑在**应用级**作用域而不是 [lifecycleScope]：
     * 删除是用户已经确认过的动作，不该因为界面被销毁而中途取消 ——
     * 取消时已经删成功的文件不会回写账本，设置页会一直显示「N 个原文件删不掉」。
     */
    private fun performFinalDelete(uris: List<Uri>) {
        // 界面可能先被销毁，所以这里只捕获不依赖 Activity 实例的东西：
        // 应用上下文、已经解析好的文案、以及 ViewModel 的引用。
        val appContext = applicationContext
        val successTemplate = getString(R.string.toast_cleaned_originals)
        val manualMsg = getString(R.string.toast_delete_original_manual)
        MainApplication.applicationScope.launch(Dispatchers.IO) {
            var deletedCount = 0
            // 只回写**真正删掉**的那些 uri：
            // 只要 deletedCount > 0 就把整批 uris 标成已删除，会连同没删掉的也一起改掉，
            // 接管账本里的 DELETE_FAILED 提前变成 IMPORTED，
            // 设置页「N 个文件删不掉」提前归零，磁盘上却还留着文件 —— 账本在说谎。
            val deletedUris = mutableListOf<Uri>()
            uris.forEach { uri ->
                try {
                    val isDoc = android.provider.DocumentsContract.isDocumentUri(appContext, uri)
                    val ok =
                        if (isDoc) {
                            android.provider.DocumentsContract.deleteDocument(appContext.contentResolver, uri)
                        } else if (uri.scheme == "file") {
                            val path = uri.path
                            path != null && File(path).delete()
                        } else if (uri.scheme == "content") {
                            // 普通 media/content URI：让 provider 自己删（MediaStore 等允许时返回删除行数）
                            appContext.contentResolver.delete(uri, null, null) > 0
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
                if (deletedUris.isNotEmpty()) takeoverViewModel.markDeletesResolved(deletedUris)
                withContext(Dispatchers.Main) {
                    AppNoticeBus.success(title = successTemplate.format(deletedCount))
                }
            } else {
                // 普通 content:// 既不是 document 也不是 file 时，这里什么都删不掉。
                // 必须明确告知用户需要手动删除，否则用户会以为已经删掉了。
                withContext(Dispatchers.Main) {
                    AppNoticeBus.warning(title = manualMsg)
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
     * 主动请求缺失的运行时权限。
     * 不调用 requestPermissions 的话，Android 7~10 上 READ/WRITE_EXTERNAL_STORAGE
     * 永远拿不到，权限页又只有一个"打开设置"按钮，等于把整个应用锁死。
     *
     * 通知权限**不申请**：全应用已不发任何系统通知（前台服务都改成了无通知实现），
     * 索取一个用不到的权限只会让用户多看到一个弹窗。
     */
    private fun requestMissingPermissions() {
        requestStorageAccessIfMissing()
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
            // R+ 分支不能再只处理通知权限 —— 不把用户送到那个设置页，用户一次请求都不会收到，
            // 权限页永远停在未授权状态，看起来像应用坏了。
            PermissionManager.openPermissionSettings(this)
        }
    }
}
