package com.dhhxfggg.pjm.ui.screen

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composables.icons.lucide.*
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.model.Settings
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.CacheCleanup
import com.dhhxfggg.pjm.domain.util.IntegrityReport
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.domain.util.UpdateChecker
import com.dhhxfggg.pjm.domain.util.UpdateController
import com.dhhxfggg.pjm.ui.component.PjmIconButton
import com.dhhxfggg.pjm.ui.screen.aiproviders.AiProvidersNavState
import com.dhhxfggg.pjm.ui.screen.aiproviders.AiProvidersScreen
import com.dhhxfggg.pjm.ui.viewmodel.SettingsErrorTemplates
import com.dhhxfggg.pjm.ui.viewmodel.SettingsViewModel
import com.dhhxfggg.pjm.ui.viewmodel.TakeoverViewModel
import com.dhhxfggg.pjm.ui.viewmodel.settingsErrorNotice
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 设置页。分层组织全部设置项，二级页面以「滑入一层」的方式打开而不是走路由跳转：
 * 列表始终留在下层，返回手势可以跟手，页面状态也不会丢。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    bottomPadding: Dp = 0.dp,
    // 备份已安装应用是独立路由（需要自己的搜索框与整屏列表），设置页只负责给出口
    onOpenAppBackup: () -> Unit = {},
    settingsViewModel: SettingsViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    // 直接分享源文件需要 Activity 才能 startActivity（Context 可能不是 Activity）
    val activity = context as? Activity
    val scope = rememberCoroutineScope()
    val uiState by settingsViewModel.uiState.collectAsStateWithLifecycle()
    val settings = uiState.settings
    // 设置读写/重置失败的文案模板在组合期取好（跟随语言/配置变化）；ViewModel 只给类型化原因
    val settingsError by settingsViewModel.settingsError.collectAsStateWithLifecycle()
    val settingsErrorText = settingsErrorNotice(settingsError, settingsErrorTemplates()) ?: ""
    // 应用接管：主页卡片要显示已接管数量，页面本身也复用同一个 ViewModel
    val takeoverViewModel: TakeoverViewModel = hiltViewModel()
    val managedApps by takeoverViewModel.managedApps.collectAsStateWithLifecycle()
    // 设置写入失败（DataStore 抛 IOException 等）必须让用户看到：否则开关点了会自己弹回去。
    LaunchedEffect(settingsError, settingsErrorText) {
        if (settingsError == null) return@LaunchedEffect
        AppNoticeBus.warning(title = settingsErrorText)
        settingsViewModel.consumeSettingsError()
    }
    // AI 配置摘要：列表上要显示「到底配没配」，不能只写「AI 助手」。
    // 读的是**注入的单例**（Hilt 提供），不能自己 new 一个 ——
    // 那会造出第二个 DataStore 实例并当场崩（见 AiProviderStore 的注释）。
    val aiProviderStore = remember { EntryPointAccessors.fromApplication(context.applicationContext, SettingsAppEntryPoint::class.java).aiProviderStore() }
    val contextBudgetStore = remember { EntryPointAccessors.fromApplication(context.applicationContext, SettingsAppEntryPoint::class.java).chatContextBudgetStore() }
    // 摘要订阅 store 的 active 流：切换当前模型/服务后，即使设置首页仍在组合中，
    // 返回列表时显示的也是新值，不再依赖 LaunchedEffect(Unit) 的一次性快照。
    val activeAiProfile by aiProviderStore.active.collectAsStateWithLifecycle(initialValue = null)
    val aiSummary: String? =
        activeAiProfile?.let { active ->
            // 优先用服务端给的**好看名字**（`label`），退回落请求里那份 id。
            "${active.displayName} · ${active.currentModel?.label ?: active.currentModelName}"
        }
    var currentPage by remember { mutableStateOf<SettingsPage?>(null) }

    // 模型服务页的层内导航（列表 → 某份档案详情）。
    // 状态放在这里，是为了让设置页的顶栏能跟着变标题、返回键能先退回列表 ——
    // 否则屏幕上会出现两个返回箭头，用户不知道点哪个。
    val aiProvidersNav = remember { AiProvidersNavState() }

    // 人格库页的层内导航，同理。
    val aiPersonasNav = remember { AiPersonasNavState() }

    // 清理缓存/日志后让诊断页立刻重新算占用，不用退出再进来
    var maintenanceRefresh by remember { mutableIntStateOf(0) }

    // 正在显示（或正在滑出）的二级页面：关闭后等滑出动画跑完再撤掉
    var lastPage by remember { mutableStateOf<SettingsPage?>(null) }

    // 二级页面开合进度：0 = 完全在屏幕右侧外面，1 = 完全打开。
    // 只在 graphicsLayer 的 draw 阶段读取，手势过程中不触发任何重组。
    val pageOpen = remember { Animatable(0f) }

    // 当前页下面那一层：有父页面时是父页面（三层结构），没有时才是设置列表。
    val underPage = lastPage?.let(::settingsPageParent)

    LaunchedEffect(currentPage) {
        val target = currentPage
        if (target == null) {
            // 关闭：先滑出去再撤掉。即使动画被打断，lastPage 也一定会被清掉，
            // 所以不存在"卡在某页出不去"的状态。
            runCatching { pageOpen.animateTo(0f, tween(160)) }
            if (currentPage == null) lastPage = null
            return@LaunchedEffect
        }
        if (settingsPageDepth(target) > settingsPageDepth(lastPage)) {
            // 进一层：新页面从右侧滑入
            lastPage = target
            runCatching {
                pageOpen.snapTo(0f)
                pageOpen.animateTo(1f, tween(220))
            }
        } else if (pageOpen.value < 1f || lastPage != target) {
            // 退一层：上层先滑出，再让父页面直接补满。手势提交时它已经被滑到底，
            // 再补一次「从右滑入」会来回滑动；父页面一直在原位，直接 snap 到 1 即可。
            runCatching { pageOpen.animateTo(0f, tween(160)) }
            lastPage = target
            pageOpen.snapTo(1f)
        }
    }
    // 返回键、左上角按钮：同步改状态，不等任何动画
    val closePage: () -> Unit = { currentPage = null }

    // 有的二级页自己还有一层（模型服务 → 某份档案、人格 → 某份人格）。
    // 返回必须**先退层内那一层**：系统返回键若直接退到设置主页，刚才改到一半的页面
    // 就没了。左上角按钮与系统返回共用同一个 lambda，两条返回路径才不会分叉。
    val hasInnerLevel =
        (currentPage == SettingsPage.AiProviders && aiProvidersNav.detailId != null) ||
            (currentPage == SettingsPage.AiPersonas && aiPersonasNav.detailId != null)

    val goBackOneLevel: () -> Unit = {
        when {
            currentPage == SettingsPage.AiProviders && aiProvidersNav.goBack() -> Unit
            currentPage == SettingsPage.AiPersonas && aiPersonasNav.goBack() -> Unit
            else -> {
                val page = currentPage
                if (page == null) {
                    // 没有二级页面时设置页本身就是最外层：退出到上一屏（左上角按钮也走这个 lambda）。
                    onBack()
                } else {
                    // 有父页面就先退一层（AI 子页 → AI 助手、均衡器 → 音频播放），
                    // 没有父页面才退回设置列表。
                    // 父页面只认 settingsPageParent 这一份表 —— 在这里另抄一份就会和层级表分叉，
                    // 「退完直接掉回设置首页、跨过中间那层」正是这么来的。
                    val parent = settingsPageParent(page)
                    if (parent != null) currentPage = parent else closePage()
                }
            }
        }
    }

    // 手势提交时执行最新一份退栈动作：handler 的 lambda 可能跨多次重组存活（详情页返回会
    // 让它重建），捕获旧的 goBackOneLevel 会拿过期状态判断，出现「一次返回退两级」。
    val goBackOnCommit by rememberUpdatedState(goBackOneLevel)

    // 返回手势与按键：退栈动作只有 goBackOneLevel 一个来源，避免两条路径分叉。
    // hasInnerLevel 只决定「手势动画像不像」：有层内导航时整页滑动与退内层对不上，
    // 那种情况退回普通 BackHandler（它同样只调 goBackOneLevel）。
    if (settings.predictiveBackEnabled && !hasInnerLevel) {
        PredictiveBackHandler(enabled = currentPage != null) { progress ->
            try {
                progress.collect { event -> pageOpen.snapTo(1f - event.progress) }
                // collect 正常结束 = 手势已提交：只退一级。
                goBackOnCommit()
            } catch (cancel: CancellationException) {
                // 手势取消：滑回打开状态并 rethrow（API 约定，吞掉会被当成已提交而连跳）。
                scope.launch {
                    if (currentPage != null) runCatching { pageOpen.animateTo(1f, tween(160)) }
                }
                throw cancel
            }
        }
    } else {
        BackHandler(enabled = currentPage != null) { goBackOneLevel() }
    }

    // 资源加载（在组合期取好：用 LocalContext.getString 不会跟随语言/配置变化）
    val systemCleanedMsg = stringResource(R.string.toast_system_cleaned)
    val noDuplicatesMsg = stringResource(R.string.toast_no_duplicates)
    val shareLogsTitle = stringResource(R.string.chooser_title_share_logs)
    val exportFailedMsg = stringResource(R.string.error_export_failed_simple)
    val authGrantedMsg = stringResource(R.string.toast_auth_granted)
    val authGrantedSessionMsg = stringResource(R.string.toast_auth_granted_session)
    val logsClearedMsg = stringResource(R.string.status_logs_cleared)
    val resettingMsg = stringResource(R.string.status_resetting)
    val resetDoneMsg = stringResource(R.string.status_reset_done)

    // Launchers
    var showPjmFolderPicker by remember { mutableStateOf(false) }
    var showMergedFolderPicker by remember { mutableStateOf(false) }
    // 授权后的目标动作："cache"=回到缓存选择器 / "merged"=回到已合并选择器 / null=同样回到缓存选择器
    var pendingSafAction by remember { mutableStateOf<String?>(null) }
    // 刚授权成功的 tree URI（即使尚未持久化也在本会话内有效），
    // 传给选择器用于穿透进入应用目录。
    var lastSafTreeUri by remember { mutableStateOf<Uri?>(null) }
    val biliAuthLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == android.app.Activity.RESULT_OK) {
                val uri = result.data?.data
                if (uri != null) {
                    val action = pendingSafAction
                    var persisted = false
                    try {
                        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        context.contentResolver.takePersistableUriPermission(uri, flags)
                        persisted = true
                        settingsViewModel.updateSetting(Settings.KEY_BILI_ROOT_URI, uri.toString())
                    } catch (e: Exception) {
                        // Android 13+ 不允许持久化 Android/data 子树的权限，这里抛异常是预期行为：
                        // 授权在本会话内依然有效，uri 仍可用于穿透浏览。
                        PjmLogger.w("SettingsScreen", "Android/data 授权无法持久化（13+ 预期），会话内仍有效", e)
                        settingsViewModel.updateSetting(Settings.KEY_BILI_ROOT_URI, uri.toString())
                    }
                    // 记录会话内授权树，重开选择器时传入，用户可立即点开应用内部文件夹
                    lastSafTreeUri = uri
                    // 回到对应选择器（用户可自由浏览应用内部，选目录后确定扫描）
                    // 注意：这里只构造「稍后要执行」的 lambda，不要顺手把 uri 写进外层变量 ——
                    // 紧接着两行会把两个 picker 都置 false，提前赋值只会被覆盖。
                    val reopenPicker: () -> Unit =
                        when (action) {
                            "merged" -> {
                                { showMergedFolderPicker = true }
                            }
                            else -> {
                                { showPjmFolderPicker = true }
                            }
                        }
                    showPjmFolderPicker = false
                    showMergedFolderPicker = false
                    scope.launch {
                        kotlinx.coroutines.delay(300)
                        reopenPicker()
                    }
                    AppNoticeBus.success(
                        title = if (persisted) authGrantedMsg else authGrantedSessionMsg,
                    )
                    pendingSafAction = null
                }
            }
        }

    // 授权一律用最朴素的 ACTION_OPEN_DOCUMENT_TREE：
    //   1. 不用 setPackage("com.google.android.documentsui") 指定 AOSP 包名，
    //      国产 ROM（MIUI/ColorOS/EMUI 等）的定制文件管理器不认，会污染 intent；
    //   2. 不传 EXTRA_INITIAL_URI，厂商定制文件管理器大多不支持，
    //      收到后反而会打开到错误位置或空白页。
    // 交给系统文件管理器的默认行为，由用户自行导航到「内部存储 → Android」后授权。
    val launchSafAuth: (String?) -> Unit = { _ ->
        val intent =
            Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
                // 不 setPackage、不传 EXTRA_INITIAL_URI —— 让系统默认文件管理器决定
            }
        biliAuthLauncher.launch(intent)
    }

    // 组合期取好文案：LocalContext.getString 不会跟随语言/配置变化（lint: LocalContextGetResourceValueCall）
    val bgSetMsg = stringResource(R.string.toast_bg_set)
    // 背景设置失败也必须让用户知道：否则界面毫无变化，
    // 用户只会以为「这张图不行」，实际却是复制失败、旧背景还在用
    val bgSetFailedMsg = stringResource(R.string.error_read_failed)

    val bgImagePicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            uri?.let { source ->
                scope.launch(Dispatchers.IO) {
                    // 背景图文件名带时间戳：每次选择后 URI 都不同，
                    // AppTheme 的 remember 依赖才会失效、Coil 缓存键才会变，新图才会真正生效。
                    val bgFile = File(context.filesDir, "custom_background_${System.currentTimeMillis()}.jpg")
                    // 顺序必须是「先写新图 → 校验通过 → 落设置 → 最后删旧图」。
                    // 反过来的话，一旦复制失败，旧图已经被删掉而新图并不存在，
                    // 设置项还指着那个已被删掉的旧文件，用户的背景直接消失。
                    val failure = copyBackgroundImage(context, source, bgFile)
                    if (failure != null) {
                        // 失败时旧背景与设置一律不动，只提示用户重试
                        withContext(Dispatchers.Main) {
                            AppNoticeBus.warning(title = bgSetFailedMsg, detail = failure.takeIf { it.isNotBlank() })
                        }
                        return@launch
                    }
                    withContext(Dispatchers.Main) {
                        settingsViewModel.updateSetting(Settings.KEY_CUSTOM_BACKGROUND_URI, bgFile.toUri().toString())
                        AppNoticeBus.success(title = bgSetMsg)
                    }
                    // 旧背景文件的清理不在这里做，而是交给下面的 LaunchedEffect：
                    // 设置是异步落库的，写失败时设置项仍指着旧文件，
                    // 这时把旧文件删掉就等于让用户的背景凭空消失。
                }
            }
        }

    // 旧背景文件的清理放在「设置项真的变成新文件之后」：
    // 设置是异步落库的，写失败时设置项仍指着旧文件，
    // 这时删掉旧文件就等于让用户的背景凭空消失（存着的设置指向已删文件）。
    // 只删比当前背景更早写入的其它文件，避免误删正在写入中的新图。
    LaunchedEffect(settings.customBackgroundUri) {
        val bgUri = settings.customBackgroundUri?.let { Uri.parse(it) } ?: return@LaunchedEffect
        // 只认本应用自己写下的 file:// 路径：解析不出路径就当没有背景，
        // 绝不能因为路径解析失败就把所有 custom_background_* 当成孤儿删掉
        if (bgUri.scheme != "file") return@LaunchedEffect
        val bgPath = bgUri.path ?: return@LaunchedEffect
        withContext(Dispatchers.IO) {
            val current = File(bgPath)
            val currentModified = current.lastModified()
            // 当前背景文件不在了：分不清哪个才是「正在用的那张」，一律不删，
            // 免得把用户刚选好的新图当成旧文件清掉
            if (currentModified <= 0L) return@withContext
            val files = context.filesDir.listFiles() ?: return@withContext
            files.forEach { f ->
                if (!f.name.startsWith("custom_background_")) return@forEach
                if (f.name == current.name) return@forEach
                // 只删比当前背景更早写入的旧文件
                if (f.lastModified() < currentModified) f.delete()
            }
        }
    }

    // 对话框状态
    var integrityResults by remember { mutableStateOf<IntegrityReport?>(null) }
    // 检查未完成时的具体原因（任务被占用 / 重建失败）。
    //
    // 存**资源 id** 而不是取好的字符串：这些值在 IO 回调里产生，
    // 而 `LocalContext.current.getString` 不是配置感知的 —— 取值那一刻的语言
    // 会被一直沿用到对话框关闭，用户中途切了语言就会看到旧语言的提示。
    // 存 id、到组合期再用 `stringResource` 解析，才能跟着配置走。
    var integrityFailureRes by remember { mutableStateOf<Int?>(null) }
    var showBiliAuthExplanation by remember { mutableStateOf(false) }
    var showFactoryResetConfirm by remember { mutableStateOf(false) }
    var showClearLogsConfirm by remember { mutableStateOf(false) }
    var showRandomShareDialog by remember { mutableStateOf(false) }

    // 检查更新：同一个弹窗承担「检查中 → 结果」两个阶段（见下方弹窗）
    var showUpdateDialog by remember { mutableStateOf(false) }
    var isCheckingUpdate by remember { mutableStateOf(false) }
    var updateCheckResult by remember { mutableStateOf<UpdateChecker.CheckResult?>(null) }

    // 应用内下载状态统一由进程级的 UpdateController 持有：状态若放在本页的 remember 里，
    // 离开设置页或旋转屏幕就会丢，挂在 rememberCoroutineScope() 上的下载协程也会被取消。
    val updateDownloadProgress by UpdateController.downloadProgress.collectAsStateWithLifecycle()
    val updateDownloadMessage by UpdateController.message.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Text(
                        text =
                            when (currentPage) {
                                SettingsPage.Appearance -> stringResource(R.string.settings_cat_adaptive)
                                SettingsPage.Ingestion -> stringResource(R.string.settings_cat_ingestion)
                                SettingsPage.Bilibili -> stringResource(R.string.settings_cat_bili)
                                SettingsPage.Discovery -> stringResource(R.string.settings_title_discovery)
                                SettingsPage.BottomTabs -> stringResource(R.string.settings_title_bottom_tabs)
                                SettingsPage.AppsTakeover -> stringResource(R.string.settings_title_app_takeover)
                                SettingsPage.Audio -> stringResource(R.string.settings_title_audio_playback)
                                SettingsPage.Equalizer -> stringResource(R.string.eq_title)
                                SettingsPage.Transfer -> stringResource(R.string.settings_title_transfer)
                                SettingsPage.Ai -> stringResource(R.string.settings_title_ai)
                                // 打开某份档案详情时，标题换成档案名，让用户知道正在改哪一份。
                                SettingsPage.AiProviders -> aiProvidersNav.detailTitle ?: stringResource(R.string.ai_providers_title)
                                SettingsPage.AiPersonas ->
                                    aiPersonasNav.detailTitle ?: stringResource(R.string.ai_personas_title)
                                SettingsPage.AiMemory -> stringResource(R.string.settings_title_ai_memory)
                                SettingsPage.AiEmbedding -> stringResource(R.string.settings_title_ai_embedding)
                                SettingsPage.AiTasks -> stringResource(R.string.settings_title_ai_tasks)
                                SettingsPage.AiSearch -> stringResource(R.string.settings_title_ai_search)
                                SettingsPage.AiPermissions -> stringResource(R.string.settings_title_ai_permissions)
                                SettingsPage.AiContextBudget -> stringResource(R.string.ai_hub_context_budget)
                                SettingsPage.Plugins -> stringResource(R.string.settings_title_plugins)
                                SettingsPage.AiMemoryList -> stringResource(R.string.ai_memory_manage)
                                SettingsPage.AiKnowledgeList -> stringResource(R.string.ai_knowledge_manage)
                                SettingsPage.Maintenance -> stringResource(R.string.settings_cat_maintenance)
                                SettingsPage.FullBackup -> stringResource(R.string.pjm_backup_entry_title)
                                SettingsPage.FileAccessPermissions -> stringResource(R.string.file_perm_entry_title)
                                null -> stringResource(R.string.settings_title)
                            },
                        style = MaterialTheme.typography.titleMedium,
                    )
                },
                navigationIcon = {
                    // 返回是通用图标，不再加小字；图标自带 contentDescription 供读屏使用。
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        // 模型服务/人格页有自己的层内导航（列表 → 详情）：
                        // 先在层内退一层，退无可退才退出本页。
                        // 与系统返回键走同一个 lambda（见 goBackOneLevel）。
                        PjmIconButton(
                            icon = if (currentPage == null) Lucide.ArrowLeft else Lucide.ChevronLeft,
                            contentDescription = stringResource(R.string.action_back),
                            onClick = { goBackOneLevel() },
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
            )
        },
        containerColor = Color.Transparent,
    ) { padding ->
        // 和首页保持一致：内容铺满整屏、一直滚到底，
        // 每条列表末尾用 SettingsBottomSpacer() 补出底栏高度。
        //
        // 若把内容区裁到「底栏胶囊上方」，底栏那条永远是空白壁纸，
        // 底栏会和下方内容割裂开。
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(top = padding.calculateTopPadding()),
        ) {
            // 返回手势进行中，下层把「上一页」一起滑进来，上层二级页面同时右移。
            // 列表常驻在最底层；平时整体移出屏幕左侧（不可见），手势时跟手滑入。
            // 注意：这里只读 graphicsLayer 的 draw 阶段状态，不读进组合 —— 否则每个手势事件
            // 都会重组合整个设置页，拖拽时会掉帧甚至白屏。
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            // 没有二级页面时，列表无条件停在原位（不依赖任何动画进度），
                            // 这样"设置页一片空白/出不来"从结构上不可能出现。
                            //
                            // 有父页面在场时再往左让一整屏：三层结构里列表在最底下，
                            // 它不能和父页面停在同一个位置，否则两层文字叠在一起。
                            translationX =
                                if (lastPage == null) {
                                    0f
                                } else {
                                    -size.width * (pageOpen.value + if (underPage != null) 1f else 0f)
                                }
                        },
            ) {
                MainCategoryList(
                    settings = settings,
                    settingsViewModel = settingsViewModel,
                    managedAppCount = managedApps.size,
                    aiSummary = aiSummary,
                    onNavigate = { currentPage = it },
                    onOpenAppBackup = onOpenAppBackup,
                )
            }
            // 二级页面内容的唯一渲染处：上层（正在显示的页）与下层（它的父页面）共用同一份
            // `when`。写成两处的话，新增一个二级页就要记住在两个地方各加一遍。
            //
            // 二级页面自己不画背景：底下的列表层已经有同一张壁纸，
            // 预测性返回拖到一半时两层都会绘制，再画一次就会看到两个同样的背景叠在一起。
            // 这里保持透明，移动的只是上层内容本身。
            val subPageContent: @Composable (SettingsPage) -> Unit = { shownPage ->
                when (shownPage) {
                    SettingsPage.Appearance ->
                        AppearanceSettings(
                            settings = settings,
                            settingsViewModel = settingsViewModel,
                            onSelectBg = { bgImagePicker.launch(arrayOf("image/*")) },
                        )
                    SettingsPage.Ingestion ->
                        IngestionSettings(
                            settings = settings,
                            settingsViewModel = settingsViewModel,
                        )
                    SettingsPage.Bilibili ->
                        BilibiliSettings(
                            settings = settings,
                            settingsViewModel = settingsViewModel,
                            onOpenPicker = { showPjmFolderPicker = true },
                            onOpenMergedPicker = { showMergedFolderPicker = true },
                        )
                    SettingsPage.Discovery ->
                        DiscoverySettings(settings = settings, settingsViewModel = settingsViewModel)
                    SettingsPage.BottomTabs ->
                        BottomTabsSettings(settings = settings, settingsViewModel = settingsViewModel)
                    SettingsPage.AppsTakeover ->
                        AppsTakeoverSettings(takeoverViewModel = takeoverViewModel)
                    SettingsPage.Transfer ->
                        TransferSettings()
                    SettingsPage.Audio ->
                        AudioPlaybackSettings()
                    SettingsPage.Equalizer -> EqualizerPage()
                    SettingsPage.Ai ->
                        AiSettings(
                            onOpenProviders = { currentPage = SettingsPage.AiProviders },
                            onOpenPersonas = { currentPage = SettingsPage.AiPersonas },
                            onOpenMemory = { currentPage = SettingsPage.AiMemory },
                            onOpenEmbedding = { currentPage = SettingsPage.AiEmbedding },
                            onOpenTasks = { currentPage = SettingsPage.AiTasks },
                            onOpenSearch = { currentPage = SettingsPage.AiSearch },
                            onOpenPermissions = { currentPage = SettingsPage.AiPermissions },
                            onOpenContextBudget = { currentPage = SettingsPage.AiContextBudget },
                            onOpenPlugins = { currentPage = SettingsPage.Plugins },
                        )
                    SettingsPage.AiProviders ->
                        AiProvidersScreen(navState = aiProvidersNav)
                    SettingsPage.AiPersonas ->
                        AiPersonasScreen(navState = aiPersonasNav)
                    SettingsPage.AiMemory ->
                        AiMemorySettings(
                            onOpenMemoryList = { currentPage = SettingsPage.AiMemoryList },
                            onOpenKnowledgeList = { currentPage = SettingsPage.AiKnowledgeList },
                        )
                    SettingsPage.AiEmbedding -> AiEmbeddingSettings()
                    SettingsPage.AiTasks -> AiTaskSettings()
                    SettingsPage.AiSearch -> AiSearchSettings()
                    SettingsPage.AiPermissions -> AiPermissionSettings()
                    SettingsPage.AiContextBudget -> AiContextBudgetSettings(store = contextBudgetStore)
                    SettingsPage.Plugins -> PluginsSettings(onOpenProviderProfile = openPluginProviderProfile(aiProvidersNav) { currentPage = SettingsPage.AiProviders })
                    SettingsPage.AiMemoryList -> AiMemoryListScreen()
                    SettingsPage.AiKnowledgeList -> AiKnowledgeListScreen()
                    SettingsPage.FullBackup -> FullBackupSettingsPage()
                    SettingsPage.FileAccessPermissions -> FileAccessPermissionsPage()
                    SettingsPage.Maintenance ->
                        MaintenanceSettings(
                            settingsViewModel = settingsViewModel,
                            refreshToken = maintenanceRefresh,
                            onCheckUpdate = {
                                if (isCheckingUpdate) return@MaintenanceSettings
                                // 先显示弹窗，再开始网络检查
                                showUpdateDialog = true
                                isCheckingUpdate = true
                                updateCheckResult = null
                                scope.launch {
                                    val result = UpdateChecker.checkForUpdate(context)
                                    updateCheckResult = result
                                    isCheckingUpdate = false
                                }
                            },
                            onCheckIntegrity = {
                                scope.launch(CabinetManager.PjmDispatchers.IO) {
                                    settingsViewModel.checkIntegrity { results ->
                                        if (results == null) {
                                            // 检查没跑完（任务占用 / 读取失败）：如实说「未完成」，
                                            // 绝不呈现成「一切正常」（#155）
                                            integrityFailureRes = R.string.msg_integrity_failed
                                            integrityResults = null
                                        } else {
                                            integrityFailureRes = null
                                            integrityResults = results
                                        }
                                    }
                                }
                            },
                            onExportLogs = { exportPjmLogs(context, shareLogsTitle, exportFailedMsg) },
                            onClearCache = {
                                scope.launch(CabinetManager.PjmDispatchers.IO) {
                                    // 同一任务防连点，不同任务可并发
                                    if (!CabinetManager.tryBeginOperation(CabinetManager.TASK_CLEAR_CACHE)) return@launch
                                    try {
                                        // 清缓存是秒级短任务，不挂进度卡（会与提示条在 TopCenter 重叠）。
                                        // 清哪些、算多大都归 CacheCleanup：统计口径与清理清单是同一份，
                                        // 不会出现「显示 80MB、清完还剩 60MB」。持久化缩略图
                                        // （filesDir/thumbnails）与 Coil 磁盘缓存（filesDir/pjm_thumbnail_cache）
                                        // 是半永久派生数据，不在清单里也不动；只清内存里的解码结果，
                                        // 否则列表看起来「清了缓存还是老样子」。
                                        // pjm_named_share 等正在被外部读取的分享副本也不动（各自走 24h TTL）。
                                        val result =
                                            runCatching { CacheCleanup.clear(context.cacheDir, updatesBusy = UpdateController.isDownloading()) }
                                                .onFailure { PjmLogger.w("SettingsScreen", "清理缓存失败", it) }
                                                .getOrNull()
                                        runCatching {
                                            coil3.SingletonImageLoader
                                                .get(context)
                                                .memoryCache
                                                ?.clear()
                                        }.onFailure { PjmLogger.w("SettingsScreen", "清理图片内存缓存失败", it) }
                                        result?.failedNames?.forEach { PjmLogger.w("SettingsScreen", "缓存条目未能删除: $it") }
                                        // 清理已在 IO 线程同步完成，再递增 refreshToken，诊断页重算时读到的就是清理后的真实占用。
                                        withContext(Dispatchers.Main) {
                                            notifyCacheCleanupResult(context, result, systemCleanedMsg)
                                            maintenanceRefresh++
                                        }
                                    } finally {
                                        CabinetManager.endOperation(CabinetManager.TASK_CLEAR_CACHE)
                                    }
                                }
                            },
                            // 清日志是不可撤销的：先弹确认，避免误触丢掉当次问题现场。
                            onClearLogs = { showClearLogsConfirm = true },
                            onFactoryReset = { showFactoryResetConfirm = true },
                            onRandomShare = { showRandomShareDialog = true },
                        )
                }
            }
            // 父页面层：三层结构（设置列表 → AI 助手 → 模型服务/人格、音频播放 → 均衡器）
            // 里夹在中间的那一层。预测性返回跟手时**滑进来的必须是它** ——
            // 原来这里固定是设置列表，于是上层往右、列表往左，同一屏里两个方向都在动，
            // 用户看到的就是「返回时整页在左右乱滑」。
            val under = underPage
            if (under != null) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer { translationX = -size.width * pageOpen.value },
                ) {
                    subPageContent(under)
                }
            }
            // 上层：当前页。打开时从右侧滑入，关闭时滑出去再撤掉
            val shown = lastPage
            if (shown != null) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer { translationX = size.width * (1f - pageOpen.value) },
                ) {
                    subPageContent(shown)
                }
            }
        }
    }

    // 全局对话框（实现见 SettingsDialogHosts.kt）
    BiliAuthExplanationDialog(
        visible = showBiliAuthExplanation,
        onDismiss = { showBiliAuthExplanation = false },
        onGoGrant = {
            showBiliAuthExplanation = false
            launchSafAuth(null)
        },
    )
    SettingsFolderPickerHosts(
        showPjmFolderPicker = showPjmFolderPicker,
        showMergedFolderPicker = showMergedFolderPicker,
        lastSafTreeUri = lastSafTreeUri,
        onDismissPjm = { showPjmFolderPicker = false },
        onSelectedPjm = { selectedUri ->
            showPjmFolderPicker = false
            settingsViewModel.scanBiliCache(selectedUri)
        },
        onRequestSafPjm = { pkg ->
            pendingSafAction = if (pkg != null) "cache" else null
            launchSafAuth(pkg)
        },
        onDismissMerged = { showMergedFolderPicker = false },
        onSelectedMerged = { selectedUri ->
            showMergedFolderPicker = false
            settingsViewModel.scanBiliMerged(selectedUri)
        },
        onRequestSafMerged = { pkg ->
            pendingSafAction = if (pkg != null) "merged" else null
            launchSafAuth(pkg)
        },
    )
    ClearLogsConfirmDialog(
        visible = showClearLogsConfirm,
        onDismiss = { showClearLogsConfirm = false },
        onConfirm = {
            showClearLogsConfirm = false
            clearLogs(scope, context, logsClearedMsg) { maintenanceRefresh++ }
        },
    )
    FactoryResetConfirmDialog(
        visible = showFactoryResetConfirm,
        onDismiss = { showFactoryResetConfirm = false },
        onConfirm = {
            showFactoryResetConfirm = false
            performFactoryReset(scope, settingsViewModel, resettingMsg, resetDoneMsg)
        },
    )
    RandomShareDialog(
        visible = showRandomShareDialog,
        activity = activity,
        settingsViewModel = settingsViewModel,
        onDismiss = { showRandomShareDialog = false },
    )
    SettingsUpdateDialogHost(
        showUpdateDialog = showUpdateDialog,
        checking = isCheckingUpdate,
        result = updateCheckResult,
        onDismissRequest = {
            showUpdateDialog = false
            if (!isCheckingUpdate) updateCheckResult = null
        },
        onDownload = { available ->
            showUpdateDialog = false
            updateCheckResult = null
            // 下载交给进程级的 UpdateController：离开设置页也不会被取消。
            // 横幅的「可用更新」状态与设置页检查结果共用同一条数据。
            UpdateController.publishAvailable(available)
            UpdateController.startDownload(context)
        },
        onClose = {
            showUpdateDialog = false
            updateCheckResult = null
        },
    )
    SettingsUpdateDownloadDialogs()
    SettingsIntegrityDialogHost(
        integrityResults = integrityResults,
        integrityFailureRes = integrityFailureRes,
        settingsViewModel = settingsViewModel,
        onResultsChange = { integrityResults = it },
        onFailureResChange = { integrityFailureRes = it },
    )
    SettingsResultDialogHost(uiState = uiState, settingsViewModel = settingsViewModel)
}

/** 设置错误提示的本地化模板：必须在组合期取（`stringResource` 才能跟随语言/配置）。 */
@Composable
private fun settingsErrorTemplates(): SettingsErrorTemplates =
    SettingsErrorTemplates(
        read = stringResource(R.string.settings_error_read),
        readDetail = stringResource(R.string.settings_error_read_detail, "%s"),
        save = stringResource(R.string.settings_error_save),
        saveDetail = stringResource(R.string.settings_error_save_detail, "%s"),
        reset = stringResource(R.string.settings_error_reset),
        resetDetail = stringResource(R.string.settings_error_reset_detail, "%s"),
        unknownKey = stringResource(R.string.settings_error_unknown_key, "%s"),
    )
