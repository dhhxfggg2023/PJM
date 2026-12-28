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
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.domain.util.OriginalFileDeleter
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

/**
 * PJM 终端控制器 - 安全与稳定性核心。
 *
 * 这里只放 Activity 必须自己做的事：生命周期与隐私盾（后台时屏蔽最近任务快照）、
 * 系统删除授权 launcher、外部 Intent 的入口，以及 `setContent` 的入口。
 * 权限按需申请，不在启动时弹权限门（见 MainActivityIntentHandler 与具体功能入口）。
 * 具体实现见：
 * - 界面装配：`MainActivityRoot.kt`
 * - 浮层与对话框：`ui/component/MainOverlays.kt`
 * - 外部 Intent 解析：`MainActivityIntentHandler.kt`
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private val settingsViewModel: SettingsViewModel by viewModels()
    private val cryptoViewModel: CryptoViewModel by viewModels()

    // 只用于「系统授权删除成功后回写接管账本」：删除发生在 Activity 侧，
    // 后台扫描引擎无从得知，账本里的 DELETE_FAILED 需要有人改回 IMPORTED。
    private val takeoverViewModel: TakeoverViewModel by viewModels()

    private var shareGatewayUris by mutableStateOf<List<Uri>?>(null)
    private var passwordRequestInfo by mutableStateOf<String?>(null)
    private var passwordRequestWrongPw by mutableStateOf(false)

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
                        var remainingUris = partition.remaining.mapNotNull { runCatching { Uri.parse(it) }.getOrNull() }
                        val extraDeleted = mutableListOf<Uri>()
                        if (remainingUris.isNotEmpty()) {
                            // 系统框里取消勾选的项，再用路径/特权/SAF 直删通道兜底一次；仍删不掉的不进自动重试循环
                            val fallback = OriginalFileDeleter.deleteDirectly(appContext, remainingUris)
                            extraDeleted.addAll(fallback.deleted)
                            remainingUris = fallback.remaining
                        }
                        if (extraDeleted.isNotEmpty()) markTakeoverDeletesResolved(extraDeleted)
                        if (deletedUris.isNotEmpty()) markTakeoverDeletesResolved(deletedUris)
                        withContext(Dispatchers.Main) {
                            when {
                                remainingUris.isEmpty() && extraDeleted.isEmpty() ->
                                    AppNoticeBus.success(title = getString(R.string.toast_original_files_deleted))
                                remainingUris.isEmpty() ->
                                    AppNoticeBus.success(title = getString(R.string.toast_cleaned_originals).format(deletedUris.size + extraDeleted.size))
                                deletedUris.isEmpty() && extraDeleted.isEmpty() ->
                                    AppNoticeBus.warning(title = getString(R.string.toast_delete_original_manual))
                                else ->
                                    AppNoticeBus.warning(
                                        title = getString(R.string.toast_takeover_partial, candidates.size, deletedUris.size + extraDeleted.size),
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

        // 启动不做任何权限拦截或自动申请：本地资源柜/导入/阅读/播放均无需存储权限，
        // 存储类权限只在用户主动使用接管或目录扫描等具体功能时按需申请。
        intentHandler.handleIntent(intent)

        setContent {
            MainActivityRoot(
                settingsViewModel = settingsViewModel,
                cryptoViewModel = cryptoViewModel,
                initialRoute = initialRoute,
                onInitialRouteConsumed = { initialRoute.value = null },
                isShieldActive = isShieldActive,
                notice = activeNotice,
                shareUris = shareGatewayUris,
                passwordFileName = passwordRequestInfo,
                passwordIsWrongPassword = passwordRequestWrongPw,
                deletePendingUris = deletePendingUris,
                onShowNotice = { activeNotice = it },
                onDismissNotice = { activeNotice = null },
                onDismissShare = { shareGatewayUris = null },
                onDismissPassword = {
                    passwordRequestInfo = null
                    passwordRequestWrongPw = false
                },
                onDismissDeleteDialog = { deletePendingUris = null },
                onConfirmDelete = { toDelete ->
                    deletePendingUris = null
                    performFinalDelete(toDelete)
                },
                onRequestPassword = { fileName, isWrong ->
                    passwordRequestInfo = fileName
                    passwordRequestWrongPw = isWrong
                },
                onDeleteUris = { triggerSystemDelete(it) },
                onKeepScreenOn = { keep ->
                    if (keep) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    }
                },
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
        // 先尝试零弹窗直删：所有文件访问（File API 真实路径）、已授权的 SAF 树、特权通道（内置 shell / Shizuku）
        // 都能在不弹系统授权框的情况下把原件删掉；只有这些通道都删不掉的剩余项才弹系统/自定义确认框。
        MainApplication.applicationScope.launch(Dispatchers.IO) {
            val direct = OriginalFileDeleter.deleteDirectly(applicationContext, filteredUris)
            if (direct.deleted.isNotEmpty()) markTakeoverDeletesResolved(direct.deleted)
            val remaining = direct.remaining
            withContext(Dispatchers.Main) {
                if (remaining.isEmpty()) {
                    AppNoticeBus.success(title = getString(R.string.toast_cleaned_originals).format(direct.deleted.size))
                    return@withContext
                }
                launchSystemOrCustomDelete(remaining)
            }
        }
    }

    private fun launchSystemOrCustomDelete(filteredUris: List<Uri>) {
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
        val appContext = applicationContext
        val successTemplate = getString(R.string.toast_cleaned_originals)
        val manualMsg = getString(R.string.toast_delete_original_manual)
        MainApplication.applicationScope.launch(Dispatchers.IO) {
            val result = OriginalFileDeleter.deleteDirectly(appContext, uris)
            val deletedCount = result.deleted.size
            val deletedUris = result.deleted
            if (deletedCount > 0) {
                // 只回写真实删掉的 URI：未删掉的保持 DELETE_FAILED，账本不说谎
                takeoverViewModel.markDeletesResolved(deletedUris)
                withContext(Dispatchers.Main) {
                    if (result.allDeleted) {
                        AppNoticeBus.success(title = successTemplate.format(deletedCount))
                    } else {
                        AppNoticeBus.warning(title = getString(R.string.toast_takeover_partial, uris.size, deletedCount))
                    }
                }
            } else {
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
}
