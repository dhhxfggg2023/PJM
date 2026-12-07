package com.dhhxfggg.pjm.ui.screen

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composables.icons.lucide.*
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.data.model.Settings
import com.dhhxfggg.pjm.domain.ai.AiProviderStore
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.domain.util.ShareUtils
import com.dhhxfggg.pjm.domain.util.UpdateChecker
import com.dhhxfggg.pjm.domain.util.UpdateController
import com.dhhxfggg.pjm.ui.component.DangerConfirmButton
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmChip
import com.dhhxfggg.pjm.ui.component.PjmCircularProgress
import com.dhhxfggg.pjm.ui.component.PjmDuplicateCompareDialog
import com.dhhxfggg.pjm.ui.component.PjmFolderPickerDialog
import com.dhhxfggg.pjm.ui.component.PjmIconButton
import com.dhhxfggg.pjm.ui.component.PjmLinearProgress
import com.dhhxfggg.pjm.ui.component.PjmTextField
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.screen.aiproviders.AiProvidersNavState
import com.dhhxfggg.pjm.ui.screen.aiproviders.AiProvidersScreen
import com.dhhxfggg.pjm.ui.viewmodel.RandomShareMode
import com.dhhxfggg.pjm.ui.viewmodel.SettingsViewModel
import com.dhhxfggg.pjm.ui.viewmodel.TakeoverViewModel
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 设置页需要的**非组件**单例入口。
 *
 * 为什么要走 EntryPoint 而不是直接 new：
 * [com.dhhxfggg.pjm.domain.ai.AiProviderStore] 持有一个 DataStore 实例，
 * 而 DataStore 对同一文件只允许一个活跃实例 ——
 * 自己 new 一个会造出第二个，当场抛
 * `There are multiple DataStores active for the same file`。
 * 所以必须拿到 Hilt 持有的那一个。
 */
@dagger.hilt.EntryPoint
@dagger.hilt.InstallIn(dagger.hilt.components.SingletonComponent::class)
internal interface SettingsAppEntryPoint {
    fun aiProviderStore(): AiProviderStore
}

internal enum class SettingsPage {
    Appearance,
    Ingestion,
    Bilibili,
    Discovery,
    BottomTabs,
    AppsTakeover,
    Audio,
    Transfer,
    Ai,
    AiProviders,
    AiPersonas,
    Maintenance,
}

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
    // 设置写入失败（DataStore 抛 IOException 等）必须让用户看到：
    // 否则表现为「开关点了自己弹回去」，用户会反复点、以为界面卡死。
    val settingsError by settingsViewModel.settingsError.collectAsStateWithLifecycle()
    LaunchedEffect(settingsError) {
        val text = settingsError ?: return@LaunchedEffect
        AppNoticeBus.warning(title = text)
        settingsViewModel.consumeSettingsError()
    }
    // 应用接管：主页卡片要显示已接管数量，页面本身也复用同一个 ViewModel
    val takeoverViewModel: TakeoverViewModel = hiltViewModel()
    val managedApps by takeoverViewModel.managedApps.collectAsStateWithLifecycle()

    // AI 配置摘要：列表上要显示「到底配没配」，不能只写「AI 助手」。
    // 读的是**注入的单例**（Hilt 提供），不能自己 new 一个 ——
    // 那会造出第二个 DataStore 实例并当场崩（见 AiProviderStore 的注释）。
    val aiProviderStore =
        remember {
            EntryPointAccessors
                .fromApplication(
                    context.applicationContext,
                    SettingsAppEntryPoint::class.java,
                ).aiProviderStore()
        }
    var aiSummary by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        aiSummary =
            runCatching {
                val active = aiProviderStore.loadActive()
                if (active != null) {
                    // 优先用服务端给的**好看名字**（`label`），退回落请求里那份 id。
                    // 网关的 id 常是 `codearts/deepseek-v4.1-flash-1017` 这种带前缀的长串，
                    // 直接摆在设置列表里会把这一行的说明撑得很长、读不出重点。
                    "${active.displayName} · ${active.currentModel?.label ?: active.currentModelName}"
                } else {
                    null
                }
            }.getOrNull()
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
    LaunchedEffect(currentPage) {
        if (currentPage != null) {
            lastPage = currentPage
            // 打开：从右侧外面滑进来
            runCatching {
                pageOpen.snapTo(0f)
                pageOpen.animateTo(1f, tween(220))
            }
        } else {
            // 关闭：先滑出去再撤掉。即使动画被打断，lastPage 也一定会被清掉，
            // 所以不存在"卡在某页出不去"的状态。
            runCatching { pageOpen.animateTo(0f, tween(160)) }
            if (currentPage == null) lastPage = null
        }
    }
    // 返回键、左上角按钮：同步改状态，不等任何动画
    val closePage: () -> Unit = { currentPage = null }

    // 有的二级页自己还有一层（模型服务 → 某份档案、人格 → 某份人格）。
    // 返回必须**先退层内那一层**，否则用户在档案详情里按返回，会直接
    // 掉回设置主页 —— 刚才改到一半的页面没了，而且完全出乎意料。
    //
    // 这是实测出来的：从人格详情按系统返回键，页面直接退出到设置主页，
    // 而不是回到人格列表。左上角那个按钮当时是对的（它先调 goBack），
    // 两条返回路径各写一遍就必然分叉 —— 现在两者共用同一个 lambda。
    val hasInnerLevel =
        (currentPage == SettingsPage.AiProviders && aiProvidersNav.detailId != null) ||
            (currentPage == SettingsPage.AiPersonas && aiPersonasNav.detailId != null)

    val goBackOneLevel: () -> Unit = {
        when {
            currentPage == SettingsPage.AiProviders && aiProvidersNav.goBack() -> Unit
            currentPage == SettingsPage.AiPersonas && aiPersonasNav.goBack() -> Unit
            // 没有二级页面时，设置页本身就是最外层：退出到上一屏。
            // 系统返回键永远不会走到这里（BackHandler 只在 currentPage != null 时启用），
            // 但左上角按钮会用同一个 lambda，所以这一支必须存在。
            currentPage == null -> onBack()
            else -> closePage()
        }
    }

    // 有层内导航时不用预测性返回：那个手势的进度只会让**整页**滑出去，
    // 而这里要退的只是内层，两者的动效对不上（滑到一半突然跳一行）。
    // 这种情况改用普通返回键，退层内一层。
    if (settings.predictiveBackEnabled && !hasInnerLevel) {
        PredictiveBackHandler(enabled = currentPage != null) { progress ->
            try {
                progress.collect { event -> pageOpen.snapTo(1f - event.progress) }
                // 手势提交后这个协程会被系统立刻取消，所以这里只做同步状态切换，
                // 滑出动画交给上面的 LaunchedEffect
                currentPage = null
            } catch (cancel: CancellationException) {
                // 手势取消：页面滑回打开状态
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
    var integrityResults by remember { mutableStateOf<Map<String, List<FileEntity>>?>(null) }
    // 检查未完成（任务被占用 / 读取异常）时结果为空，不能走「一切正常」分支。
    var integrityCheckFailed by remember { mutableStateOf(false) }
    var showBiliAuthExplanation by remember { mutableStateOf(false) }
    var showFactoryResetConfirm by remember { mutableStateOf(false) }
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
                                SettingsPage.Transfer -> stringResource(R.string.settings_title_transfer)
                                SettingsPage.Ai -> stringResource(R.string.settings_title_ai)
                                SettingsPage.AiProviders ->
                                    // 打开某份档案详情时，标题换成档案名 ——
                                    // 用户得知道自己正在改哪一份。
                                    aiProvidersNav.detailTitle ?: stringResource(R.string.ai_providers_title)
                                SettingsPage.AiPersonas ->
                                    aiPersonasNav.detailTitle ?: stringResource(R.string.ai_personas_title)
                                SettingsPage.Maintenance -> stringResource(R.string.settings_cat_maintenance)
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
            // 返回手势进行中，下层把「上一页（设置列表）」一起滑进来：
            // 上层二级页面同时右移并垫上不透明底色，避免两层文字叠在一起。
            // 列表常驻在下层；平时整体移出屏幕左侧（不可见），手势时跟手滑入。
            // 注意：这里只读 graphicsLayer 的 draw 阶段状态，不读进组合 —— 否则每个手势事件
            // 都会重组合整个设置页，拖拽时会掉帧甚至白屏。
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            // 没有二级页面时，列表无条件停在原位（不依赖任何动画进度），
                            // 这样"设置页一片空白/出不来"从结构上不可能出现
                            translationX = if (lastPage == null) 0f else -size.width * pageOpen.value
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
            // 二级页面：只有真的打开了页面才组合。null 分支若也组合一份设置列表，
            // 返回时两层列表会同时滑入，同一画面闪两次。
            // 二级页面层：打开时从右侧滑入，关闭时滑出去再撤掉
            val shownPage = lastPage
            if (shownPage != null) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                translationX = size.width * (1f - pageOpen.value)
                            },
                ) {
                    // 二级页面自己不画背景：底下的列表层已经有同一张壁纸，
                    // 预测性返回拖到一半时两层都会绘制，再画一次就会看到两个同样的背景叠在一起。
                    // 这里保持透明，移动的只是上层内容本身。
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
                        SettingsPage.Ai ->
                            AiSettings(
                                onOpenProviders = { currentPage = SettingsPage.AiProviders },
                                onOpenPersonas = { currentPage = SettingsPage.AiPersonas },
                            )
                        SettingsPage.AiProviders ->
                            AiProvidersScreen(navState = aiProvidersNav)
                        SettingsPage.AiPersonas ->
                            AiPersonasScreen(navState = aiPersonasNav)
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
                                                integrityCheckFailed = true
                                                integrityResults = null
                                            } else {
                                                integrityCheckFailed = false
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
                                            // 清缓存是**秒级短任务**，不该走进度卡：
                                            // 进度卡是为「入库/查重/传输」这类长任务准备的，
                                            // 它和提示条都挂在 TopCenter，短任务两边同时出现
                                            // 就是用户看到的「两个重叠的通知」。
                                            // 这里只留一条完成提示（下面的 AppNoticeBus）。
                                            // 清缓存只清临时的 cacheDir 内容，绝不碰 filesDir 下的半永久缓存：
                                            //   · thumbnails/（视频、图片缩略图）
                                            //   · pjm_thumbnail_cache/（Coil 磁盘缓存）
                                            //   · image_fingerprints/（感知指纹 .txt 与灰度 .g32）
                                            // 这些数据生成代价高，删掉就要重新解码与计算。
                                            //
                                            // 不能 deleteRecursively() 整个 cacheDir：它同时是
                                            // FileProvider 暴露的目录（file_paths.xml 的 cache-path），
                                            // 分享中的规范名副本正在被外部应用读取，
                                            // 整体删除会让对方读到半个文件（#222）。
                                            // 改为按已知子目录逐个清理，未知文件保留。
                                            //
                                            // 但**规范名副本目录（pjm_named_share）不在清理范围内**：
                                            // 分享刚发起时对方应用正在读这里的文件，
                                            // 此刻删掉会让对方读到半个文件（#222）。
                                            // 它的回收交给 FileUtils 里的 24 小时 TTL
                                            // （cleanupOldNamedFiles）：副本最终会消失，
                                            // 又不会打断正在进行的分享。
                                            //
                                            // 下面删的 reader_pages / pjm_updates 只是本应用自己的中间产物
                                            // （阅读页图、下载好的安装包），外部应用不会在分享时读它们，
                                            // 删掉不影响进行中的分享。
                                            val cacheDir = context.cacheDir
                                            // 阅读器分页缓存
                                            File(cacheDir, "reader_pages").deleteRecursively()
                                            // 更新包
                                            File(cacheDir, "pjm_updates").deleteRecursively()
                                            // 临时文件：合并音视频、解压索引、RAR 条目、摘要临时文件
                                            cacheDir.listFiles()?.forEach { f ->
                                                val n = f.name
                                                if (n.startsWith("bili_merge_") ||
                                                    n.startsWith("bili_v_") ||
                                                    n.startsWith("bili_a_") ||
                                                    n.startsWith("ext_idx_") ||
                                                    n.startsWith("rar_entry_") ||
                                                    n.startsWith("digest_")
                                                ) {
                                                    f.deleteRecursively()
                                                }
                                            }
                                            // 磁盘目录删了不代表内存里没有：Coil 的内存缓存还留着旧缩略图，
                                            // 不清掉的话列表看起来「清了缓存还是老样子」。
                                            runCatching {
                                                val loader = coil3.SingletonImageLoader.get(context)
                                                loader.memoryCache?.clear()
                                                loader.diskCache?.clear()
                                            }
                                            // 只发一条提示，不再同时挂进度卡（见上面第 571 行的说明）。
                                            // maintenanceRefresh++ 触发诊断页重算占用 —— 必须放在
                                            // 主线程上下文里，且要在缓存真正删完之后。
                                            withContext(Dispatchers.Main) {
                                                AppNoticeBus.success(title = systemCleanedMsg)
                                                maintenanceRefresh++
                                            }
                                        } finally {
                                            CabinetManager.endOperation(CabinetManager.TASK_CLEAR_CACHE)
                                        }
                                    }
                                },
                                onClearLogs = {
                                    scope.launch(CabinetManager.PjmDispatchers.IO) {
                                        // 同一任务防连点，不同任务可并发
                                        if (!CabinetManager.tryBeginOperation(CabinetManager.TASK_CLEAR_LOGS)) return@launch
                                        try {
                                            // 与清缓存同理：清日志也是秒级短任务，
                                            // 只发一条提示，不挂进度卡（否则和提示条在 TopCenter 重叠）。
                                            PjmLogger.clear()
                                            withContext(Dispatchers.Main) {
                                                AppNoticeBus.success(title = logsClearedMsg)
                                                maintenanceRefresh++
                                            }
                                        } finally {
                                            CabinetManager.endOperation(CabinetManager.TASK_CLEAR_LOGS)
                                        }
                                    }
                                },
                                onFactoryReset = { showFactoryResetConfirm = true },
                                onRandomShare = { showRandomShareDialog = true },
                            )
                    }
                }
            }
        }
    }

    // 全局对话框
    if (showBiliAuthExplanation) {
        PjmAeroDialog(
            onDismissRequest = { showBiliAuthExplanation = false },
            title = stringResource(R.string.dialog_title_dir_auth),
            icon = { Icon(Lucide.ShieldAlert, null, tint = MaterialTheme.colorScheme.primary) },
            confirmButton = {
                // 这份弹窗只有一个真实动作（去系统界面授权），取消由 dismissButton 承担
                PrimaryActionButton(
                    text = stringResource(R.string.action_goto_grant),
                    onClick = {
                        showBiliAuthExplanation = false
                        launchSafAuth(null)
                    },
                )
            },
            dismissButton = { TextActionButton(text = stringResource(R.string.action_cancel), onClick = { showBiliAuthExplanation = false }) },
        ) {
            Column {
                Text(
                    stringResource(R.string.dialog_label_auth_steps),
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.dialog_msg_auth_steps), style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(R.string.dialog_msg_auth_restriction),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    if (showPjmFolderPicker) {
        PjmFolderPickerDialog(
            onDismiss = { showPjmFolderPicker = false },
            extraTreeUri = lastSafTreeUri,
            onFolderSelected = { selectedUri ->
                showPjmFolderPicker = false
                settingsViewModel.scanBiliCache(selectedUri)
            },
            onRequestSafAuth = { pkg ->
                pendingSafAction = if (pkg != null) "cache" else null
                launchSafAuth(pkg)
            },
        )
    }

    if (showMergedFolderPicker) {
        PjmFolderPickerDialog(
            onDismiss = { showMergedFolderPicker = false },
            extraTreeUri = lastSafTreeUri,
            onFolderSelected = { selectedUri ->
                showMergedFolderPicker = false
                settingsViewModel.scanBiliMerged(selectedUri)
            },
            onRequestSafAuth = { pkg ->
                pendingSafAction = if (pkg != null) "merged" else null
                launchSafAuth(pkg)
            },
        )
    }

    if (showFactoryResetConfirm) {
        PjmAeroDialog(
            onDismissRequest = { showFactoryResetConfirm = false },
            title = stringResource(R.string.dialog_title_factory_reset_confirm),
            confirmButton = {
                // 恢复出厂设置是二次确认对话框里的**危险确认**：实心红，
                // 与入口的淡红（DangerActionButton）形成强度递进。
                DangerConfirmButton(
                    text = stringResource(R.string.action_confirm_reset),
                    onClick = {
                        showFactoryResetConfirm = false
                        // 顶部横幅：与其它功能一致的完成提示
                        scope.launch(CabinetManager.PjmDispatchers.IO) {
                            // 同一任务防连点，不同任务可并发
                            if (!CabinetManager.tryBeginOperation(CabinetManager.TASK_RESET)) return@launch
                            try {
                                CabinetManager.updateProgress(
                                    0.5f,
                                    resettingMsg,
                                    taskId = CabinetManager.TASK_RESET,
                                )
                                // 用回调拿真实成败：resetAllSettings 内部是另一个协程，
                                // 直接顺序执行会在它还没跑完时就报「完成」，失败时更会
                                // 先弹「已重置」再弹「重置失败」。
                                val succeeded = kotlinx.coroutines.CompletableDeferred<Boolean>()
                                settingsViewModel.resetAllSettings { ok -> succeeded.complete(ok) }
                                val ok = succeeded.await()
                                if (ok) {
                                    CabinetManager.updateProgress(
                                        1f,
                                        resetDoneMsg,
                                        taskId = CabinetManager.TASK_RESET,
                                    )
                                    delay(1200)
                                    CabinetManager.clearProgress(CabinetManager.TASK_RESET)
                                } else {
                                    CabinetManager.clearProgress(CabinetManager.TASK_RESET)
                                }
                            } finally {
                                CabinetManager.endOperation(CabinetManager.TASK_RESET)
                            }
                        }
                    },
                )
            },
            dismissButton = { TextActionButton(text = stringResource(R.string.action_cancel), onClick = { showFactoryResetConfirm = false }) },
        ) {
            Text(stringResource(R.string.dialog_msg_factory_reset_confirm), style = MaterialTheme.typography.bodyMedium)
        }
    }

    if (showRandomShareDialog) {
        var count by remember { mutableStateOf(10) }
        var shareMode by remember { mutableStateOf(RandomShareMode.PACKAGE_PJM) }
        PjmAeroDialog(
            onDismissRequest = { showRandomShareDialog = false },
            title = stringResource(R.string.dialog_title_random_share),
            confirmButton = {
                // 随机分享的「开始」是这个弹窗唯一的前进动作
                PrimaryActionButton(
                    text = stringResource(R.string.action_start_random),
                    onClick = {
                        showRandomShareDialog = false
                        when (shareMode) {
                            RandomShareMode.PACKAGE_PJM -> settingsViewModel.randomPickAndEncrypt(count)
                            RandomShareMode.DIRECT_FILES ->
                                settingsViewModel.randomPickForDirectShare(count) { result ->
                                    shareRandomPickedFiles(activity, result.paths, result.skipped)
                                }
                        }
                    },
                )
            },
            dismissButton = { TextActionButton(text = stringResource(R.string.action_cancel), onClick = { showRandomShareDialog = false }) },
        ) {
            Column(Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.dialog_msg_random_share), style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(16.dp))
                Text(stringResource(R.string.label_random_mode), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    SegmentedButton(
                        selected = shareMode == RandomShareMode.PACKAGE_PJM,
                        onClick = { shareMode = RandomShareMode.PACKAGE_PJM },
                        shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                    ) { Text(stringResource(R.string.mode_random_package)) }
                    SegmentedButton(
                        selected = shareMode == RandomShareMode.DIRECT_FILES,
                        onClick = { shareMode = RandomShareMode.DIRECT_FILES },
                        shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                    ) { Text(stringResource(R.string.mode_random_direct)) }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text =
                        stringResource(
                            if (shareMode == RandomShareMode.PACKAGE_PJM) {
                                R.string.hint_random_package
                            } else {
                                R.string.hint_random_direct
                            },
                        ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(16.dp))
                Text(stringResource(R.string.label_random_count), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                // 常用数量快捷选择：横向可滚动，避免 UI 缩放或窄屏时 chips 溢出挤压
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(5, 10, 20, 50).forEach { n ->
                        PjmChip(
                            selected = count == n,
                            onClick = { count = n },
                            label = stringResource(R.string.label_unit_count, n),
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                // 数量输入
                PjmTextField(
                    value = count.toString(),
                    onValueChange = { input ->
                        count = input
                            .filter { it.isDigit() }
                            .take(3)
                            .toIntOrNull()
                            ?.coerceIn(1, SettingsViewModel.MAX_RANDOM_PICK) ?: count
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = stringResource(R.string.label_random_count),
                    singleLine = true,
                    keyboardOptions =
                        androidx.compose.foundation.text.KeyboardOptions(
                            keyboardType = androidx.compose.ui.text.input.KeyboardType.Number,
                        ),
                )
            }
        }
    }

    // 检查更新：一个弹窗贯穿「检查中 → 结果」。先显示弹窗（点按钮立刻弹出、里面转圈），
    // 结果回来再回填到同一个弹窗里。拆成两个弹窗会让窗口一闪一换，视觉上闪两次。
    if (showUpdateDialog) {
        val result = updateCheckResult
        PjmAeroDialog(
            onDismissRequest = {
                showUpdateDialog = false
                // 检查尚未结束时结果到达只更新状态，不再自动弹窗
                if (!isCheckingUpdate) updateCheckResult = null
            },
            title =
                when {
                    isCheckingUpdate -> stringResource(R.string.dialog_title_check_update)
                    result is UpdateChecker.CheckResult.UpdateAvailable -> stringResource(R.string.dialog_title_update_available)
                    result is UpdateChecker.CheckResult.UpToDate -> stringResource(R.string.dialog_title_update_uptodate)
                    else -> stringResource(R.string.dialog_title_update_failed)
                },
            icon =
                if (isCheckingUpdate) {
                    { PjmCircularProgress(size = 24.dp, strokeWidth = 2.dp) }
                } else {
                    null
                },
            confirmButton = {
                when (result) {
                    null -> Unit
                    is UpdateChecker.CheckResult.UpdateAvailable ->
                        // 「下载并安装」是这个弹窗唯一的前进动作
                        PrimaryActionButton(
                            text = stringResource(R.string.action_download_install),
                            onClick = {
                                showUpdateDialog = false
                                updateCheckResult = null
                                // 下载交给进程级的 UpdateController：离开设置页也不会被取消。
                                // 横幅的「可用更新」状态与设置页检查结果共用同一条数据。
                                UpdateController.publishAvailable(result)
                                UpdateController.startDownload(context)
                            },
                        )

                    else ->
                        // 已是最新 / 检查失败：这里只有「知道了」这一个出口
                        TextActionButton(
                            text = stringResource(R.string.action_dismiss),
                            onClick = {
                                showUpdateDialog = false
                                updateCheckResult = null
                            },
                        )
                }
            },
            dismissButton = {
                TextActionButton(text = stringResource(R.string.action_cancel), onClick = {
                    showUpdateDialog = false
                    updateCheckResult = null
                })
            },
        ) {
            when {
                isCheckingUpdate ->
                    Text(stringResource(R.string.dialog_msg_checking_update), style = MaterialTheme.typography.bodyMedium)
                result is UpdateChecker.CheckResult.UpdateAvailable -> {
                    Column(Modifier.fillMaxWidth()) {
                        Text(
                            stringResource(R.string.label_update_current, result.currentVersion),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            stringResource(R.string.label_update_latest, result.latestVersion),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            stringResource(R.string.msg_update_inapp_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (result.releaseNotes.isNotBlank()) {
                            Spacer(Modifier.height(12.dp))
                            Text(
                                stringResource(R.string.label_update_release_notes),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                result.releaseNotes,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 8,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                result is UpdateChecker.CheckResult.UpToDate ->
                    Text(stringResource(R.string.msg_update_uptodate, result.currentVersion), style = MaterialTheme.typography.bodyMedium)
                result is UpdateChecker.CheckResult.Failed ->
                    Text(result.message, style = MaterialTheme.typography.bodyMedium)
                else -> Unit
            }
        }
    }

    // 应用内下载进度弹窗
    updateDownloadProgress?.let { progress ->
        PjmAeroDialog(
            onDismissRequest = { },
            title = stringResource(R.string.dialog_title_downloading),
            confirmButton = {},
            dismissButton = {},
        ) {
            Column(Modifier.fillMaxWidth()) {
                PjmLinearProgress(progress = progress, modifier = Modifier.fillMaxWidth(), height = 6.dp)
                Spacer(Modifier.height(12.dp))
                Text(
                    "${(progress * 100).toInt()}%",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.msg_downloading_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    // 下载失败/安装引导弹窗
    updateDownloadMessage?.let { err ->
        PjmAeroDialog(
            onDismissRequest = { UpdateController.consumeMessage() },
            title = stringResource(R.string.dialog_title_download_failed),
            confirmButton = {
                // 兜底出口：打开浏览器手动下载是这条失败链路里唯一的前进动作
                PrimaryActionButton(
                    text = stringResource(R.string.action_browser_download),
                    onClick = {
                        UpdateController.consumeMessage()
                        updateCheckResult = null
                        UpdateChecker.openReleasePage(context)
                    },
                )
            },
            dismissButton = {
                TextActionButton(text = stringResource(R.string.action_cancel), onClick = { UpdateController.consumeMessage() })
            },
        ) {
            Text(err, style = MaterialTheme.typography.bodyMedium)
        }
    }

    if (integrityCheckFailed) {
        PjmAeroDialog(
            onDismissRequest = { integrityCheckFailed = false },
            title = stringResource(R.string.dialog_title_integrity_results),
            confirmButton = {
                TextActionButton(
                    text = stringResource(R.string.action_dismiss),
                    onClick = { integrityCheckFailed = false },
                )
            },
        ) {
            Text(stringResource(R.string.msg_integrity_failed), style = MaterialTheme.typography.bodyMedium)
        }
    }
    integrityResults?.let { results ->
        val missing = results["missing"] ?: emptyList()
        val corrupted = results["corrupted"] ?: emptyList()
        val unchecked = results["unchecked"] ?: emptyList()
        // 磁盘上有、索引里没有的文件：只有「重建索引」能修
        val orphans = results["orphans"] ?: emptyList()
        val brokenIndex = missing.isNotEmpty() || orphans.isNotEmpty()
        // 结论只有在「确实比过了」时才算没有问题：未覆盖项也要计入判断，
        // 否则库里一条指纹都没算时 missing/corrupted 为空，会误报「系统一切正常」。
        val nothingWrong = missing.isEmpty() && corrupted.isEmpty() && unchecked.isEmpty() && orphans.isEmpty()
        PjmAeroDialog(
            onDismissRequest = { integrityResults = null },
            title = stringResource(R.string.dialog_title_integrity_results),
            confirmButton = {
                // 按「哪个动作真能解决当前问题」来选主按钮，而不是一律给「知道了」：
                // 1) 索引与磁盘不一致（有行没文件 / 有文件没行）→ 「立即修复」（重建索引 + 自动重查）
                // 2) 只有未建指纹                 → 「补建指纹」（补完自动重查）
                // 3) 只有损坏                     → 重建索引修不了，如实告知需重新导入
                // 4) 都没问题                     → 「知道了」
                //
                // 旧实现只区分「有问题/没问题」，未建指纹落进「知道了」，
                // 用户看到「N 个文件未参与校验」却一个能点的办法都没有 ——
                // 这就是「报告了问题但没有解法」。而「立即修复」修完不重查，
                // 界面毫无变化，用户只能猜。
                when {
                    brokenIndex ->
                        PrimaryActionButton(
                            text = stringResource(R.string.action_repair_now),
                            onClick = {
                                integrityResults = null
                                settingsViewModel.repairAndRecheckIntegrity { recheck ->
                                    if (recheck == null) {
                                        integrityCheckFailed = true
                                    } else {
                                        integrityCheckFailed = false
                                        integrityResults = recheck
                                    }
                                }
                            },
                        )
                    corrupted.isNotEmpty() ->
                        PrimaryActionButton(
                            text = stringResource(R.string.action_compute_fingerprints),
                            onClick = {
                                integrityResults = null
                                settingsViewModel.computeMissingHashes { ok, failed ->
                                    val text =
                                        if (failed > 0) {
                                            context.resources.getString(R.string.toast_fingerprints_partial, ok, failed)
                                        } else {
                                            context.resources.getString(R.string.toast_fingerprints_done, ok)
                                        }
                                    AppNoticeBus.success(title = text)
                                    settingsViewModel.checkIntegrity { recheck ->
                                        if (recheck == null) {
                                            integrityCheckFailed = true
                                        } else {
                                            integrityCheckFailed = false
                                            integrityResults = recheck
                                        }
                                    }
                                }
                            },
                        )
                    unchecked.isNotEmpty() ->
                        PrimaryActionButton(
                            text = stringResource(R.string.action_compute_fingerprints),
                            onClick = {
                                integrityResults = null
                                settingsViewModel.computeMissingHashes { ok, failed ->
                                    // 文案在点击回调里用 context 读：这里不是组合期，
                                    // 不能用 stringResource。context.resources 取当前配置的字符串，
                                    // 与界面语言一致（本轮不涉及切换语言的即时刷新，够用）。
                                    val text =
                                        if (failed > 0) {
                                            context.resources.getString(R.string.toast_fingerprints_partial, ok, failed)
                                        } else {
                                            context.resources.getString(R.string.toast_fingerprints_done, ok)
                                        }
                                    AppNoticeBus.success(title = text)
                                    // 补完立刻重查：让用户直接看到「还有多少没覆盖」，
                                    // 而不是自己去再点一次「检查完整性」。
                                    settingsViewModel.checkIntegrity { recheck ->
                                        if (recheck == null) {
                                            integrityCheckFailed = true
                                        } else {
                                            integrityCheckFailed = false
                                            integrityResults = recheck
                                        }
                                    }
                                }
                            },
                        )
                    else ->
                        TextActionButton(
                            text = stringResource(R.string.action_dismiss),
                            onClick = { integrityResults = null },
                        )
                }
            },
            dismissButton = { TextActionButton(text = stringResource(R.string.action_cancel), onClick = { integrityResults = null }) },
        ) {
            Column {
                when {
                    !nothingWrong -> {
                        if (orphans.isNotEmpty()) {
                            Text(
                                stringResource(R.string.msg_integrity_orphans, orphans.size),
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        if (missing.isNotEmpty()) {
                            Text(
                                stringResource(R.string.msg_integrity_missing, missing.size),
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        if (corrupted.isNotEmpty()) {
                            Text(
                                stringResource(R.string.msg_integrity_corrupted, corrupted.size),
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        // 文案按实际存在的问题给，不再一句通用建议糊过去
                        Text(
                            when {
                                brokenIndex -> stringResource(R.string.msg_integrity_advice_index)
                                corrupted.isNotEmpty() -> stringResource(R.string.msg_integrity_advice_corrupted)
                                else -> stringResource(R.string.msg_integrity_advice)
                            },
                            style = MaterialTheme.typography.bodySmall,
                        )
                        // 未比对的条目与真正的问题并列说明：用户要能一眼看出「结论只覆盖了一部分」
                        if (unchecked.isNotEmpty()) {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                stringResource(R.string.msg_integrity_unchecked, unchecked.size),
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Text(stringResource(R.string.msg_integrity_unchecked_advice), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    else -> Text(stringResource(R.string.msg_integrity_ok))
                }
            }
        }
    }

    val duplicateGroups = uiState.duplicateFiles
    // 副作用必须移出组合函数体：组合是可重入、可丢弃的，若在组合期 Toast 并写状态，
    // 状态传播回来之前每次重组都会再弹一次；组合期写本组合读取的状态同样属于 Compose 禁忌，
    // 可能引发额外的重组循环。
    LaunchedEffect(duplicateGroups) {
        if (duplicateGroups != null && duplicateGroups.isEmpty()) {
            AppNoticeBus.info(title = noDuplicatesMsg)
            settingsViewModel.clearDuplicateState()
        }
    }

    duplicateGroups?.let { groups ->
        if (groups.isNotEmpty()) {
            // 对比确认弹窗：每行两张并排展示，确认无误后再勾选删除
            PjmDuplicateCompareDialog(
                groups = groups,
                onDismiss = { settingsViewModel.clearDuplicateState() },
                onConfirm = { selected -> settingsViewModel.performDeleteDuplicates(selected) },
            )
        }
    }

    uiState.biliItems?.let { items ->
        BiliScanResultDialog(items = items, onDismiss = { settingsViewModel.clearBiliState() }, onConfirm = { selected ->
            settingsViewModel.importBiliItems(selected)
        })
    }

    uiState.biliMergedVideos?.let { items ->
        BiliMergedResultDialog(items = items, onDismiss = { settingsViewModel.clearBiliMergedState() }, onConfirm = { selected ->
            settingsViewModel.importBiliMergedVideos(selected)
        })
    }
}

/**
 * 把随机抽取到的源文件交给系统分享。
 *
 * 与「打包成 .pjm」的区别只在最后一步：这里不改动文件字节，接收方拿到的是原始图片。
 * 读权限通过 [ShareUtils]（FileProvider + ClipData）授予，直接传 `file://` 在
 * Android 7+ 会抛 FileUriExposedException。
 *
 * 抽到但已不在磁盘上的会先提示，避免出现「以为发了 N 张、实际少了」的错觉。
 */
private fun shareRandomPickedFiles(
    activity: Activity?,
    filePaths: List<String>,
    skipped: Int,
) {
    if (activity == null || filePaths.isEmpty()) return
    if (skipped > 0) {
        AppNoticeBus.info(title = activity.getString(R.string.toast_random_share_skipped, skipped))
    }
    val (uris, failed) = ShareUtils.toShareUris(activity, filePaths.map(::File))
    if (failed.isNotEmpty()) {
        AppNoticeBus.warning(title = activity.getString(R.string.toast_share_partial_failed, failed.size))
    }
    val chooser =
        ShareUtils.createShareChooser(
            activity,
            uris,
            activity.getString(R.string.chooser_title_share_content),
        )
    if (chooser == null) {
        AppNoticeBus.warning(title = activity.getString(R.string.toast_share_nothing_available))
        return
    }
    runCatching { activity.startActivity(chooser) }
        .onFailure {
            PjmLogger.e("SettingsScreen", "No activity to handle share", it)
            AppNoticeBus.warning(title = activity.getString(R.string.toast_share_nothing_available))
        }
}

/**
 * 把用户选中的图片复制成新的背景文件。
 *
 * 失败时**不动旧背景**：只把这次写出来的半截/空文件删掉，由调用方保留旧背景、
 * 给出应用内提示。
 *
 * 单独校验「文件非空」的原因：openInputStream 返回 null、或复制中途失败时，
 * 目标文件可能已经存在却只有 0 字节 —— 把它当成成功写进设置，
 * 用户的背景就变成一张空图。
 *
 * @return null 表示新文件已就位、可以作为新背景；
 *         非 null 表示失败，原因文本可能为空串（失败但没有异常信息）
 */
private fun copyBackgroundImage(
    context: Context,
    source: Uri,
    target: File,
): String? =
    try {
        val input = context.contentResolver.openInputStream(source)
        if (input == null) {
            PjmLogger.w("SettingsScreen", "背景图读取失败：openInputStream 返回 null")
            target.delete()
            ""
        } else {
            input.use { stream ->
                target.outputStream().use { output -> stream.copyTo(output) }
            }
            if (target.length() > 0L) {
                null
            } else {
                PjmLogger.w("SettingsScreen", "背景图复制结果为空文件：${target.name}")
                target.delete()
                ""
            }
        }
    } catch (e: Exception) {
        PjmLogger.e("SettingsScreen", "Failed to copy background image", e)
        // 半截文件留着会被当成有效背景，这里一并清掉
        target.delete()
        e.message ?: ""
    }
