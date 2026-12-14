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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composables.icons.lucide.*
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.model.Settings
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.domain.util.AudioSettings
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.IntegrityReport
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.domain.util.UpdateChecker
import com.dhhxfggg.pjm.domain.util.UpdateController
import com.dhhxfggg.pjm.ui.component.DangerConfirmButton
import com.dhhxfggg.pjm.ui.component.PjmAeroDialog
import com.dhhxfggg.pjm.ui.component.PjmChip
import com.dhhxfggg.pjm.ui.component.PjmDuplicateCompareDialog
import com.dhhxfggg.pjm.ui.component.PjmFolderPickerDialog
import com.dhhxfggg.pjm.ui.component.PjmIconButton
import com.dhhxfggg.pjm.ui.component.PjmTextField
import com.dhhxfggg.pjm.ui.component.PrimaryActionButton
import com.dhhxfggg.pjm.ui.component.TextActionButton
import com.dhhxfggg.pjm.ui.screen.aiproviders.AiProvidersNavState
import com.dhhxfggg.pjm.ui.screen.aiproviders.AiProvidersScreen
import com.dhhxfggg.pjm.ui.theme.PjmSpacing
import com.dhhxfggg.pjm.ui.viewmodel.RandomShareMode
import com.dhhxfggg.pjm.ui.viewmodel.RepairOutcome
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

    // 均衡器的 5 段增益：音频播放页要显示摘要，均衡器页要改它。
    // 两个二级页共用的状态放在共同的所有者这里，而不是各自去读一遍磁盘 ——
    // 各自读会得到「调完返回，摘要还是旧的」。
    val eqGains =
        remember {
            mutableStateListOf<Float>().apply {
                AudioSettings.BAND_FREQS.indices.forEach { add(AudioSettings.bandGainDb(context, it)) }
            }
        }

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
            // 进一层：新页面从右侧外面滑进来
            lastPage = target
            runCatching {
                pageOpen.snapTo(0f)
                pageOpen.animateTo(1f, tween(220))
            }
        } else if (pageOpen.value < 1f || lastPage != target) {
            // 退一层：上层（还是上一页）先滑出去，再把父页面顶到前台并直接补满。
            // 手势提交时这一层**已经被手指滑到底**，再补一次「从右侧滑入」
            // 就会先向右滑出、再向右滑入 —— 用户看到的是整页来回滑。
            // 此刻父页面正好停在原位（它一直是滑入动画里的下层），
            // 所以把进度直接补到 1 不会产生任何位移。
            runCatching { pageOpen.animateTo(0f, tween(160)) }
            lastPage = target
            pageOpen.snapTo(1f)
        }
    }
    // 返回键、左上角按钮：同步改状态，不等任何动画
    val closePage: () -> Unit = { currentPage = null }

    // 有的二级页自己还有一层（模型服务 → 某份档案、人格 → 某份人格）。
    // 返回必须**先退层内那一层**，否则用户在档案详情里按返回，会直接
    // 掉回设置主页 —— 刚才改到一半的页面没了，而且完全出乎意料。
    //
    // 这是最容易犯的错：系统返回键若直接退到设置主页而不是回到人格列表，
    // 刚才改到一半的页面就没了，而且完全出乎意料。
    // 左上角那个按钮先调 goBack 所以是对的；两条返回路径各写一遍就必然分叉 ——
    // 所以两者共用同一个 lambda。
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
                    // 没有二级页面时，设置页本身就是最外层：退出到上一屏。
                    // 系统返回键永远不会走到这里（handler 只在 currentPage != null 时启用），
                    // 但左上角按钮会用同一个 lambda，所以这一支必须存在。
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

    // 手势提交时要执行的退栈动作，用 rememberUpdatedState 锁定「最新」的那一份。
    // PredictiveBackHandler 的 lambda 可能存活跨越多次重组：详情页返回会让
    // hasInnerLevel 由 true 变 false、handler 被重建；此时 lambda 里若捕获了旧的
    // goBackOneLevel，就会拿过期状态判断，出现「一次返回退两级」。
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
                // 手势取消：滑回打开状态，而且必须 rethrow —— 这是该 API 的约定，
                // 吞掉会让系统以为手势已提交，之后再补一次返回事件，正是连跳的来源。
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
                                SettingsPage.AiProviders ->
                                    // 打开某份档案详情时，标题换成档案名 ——
                                    // 用户得知道自己正在改哪一份。
                                    aiProvidersNav.detailTitle ?: stringResource(R.string.ai_providers_title)
                                SettingsPage.AiPersonas ->
                                    aiPersonasNav.detailTitle ?: stringResource(R.string.ai_personas_title)
                                SettingsPage.AiMemory -> stringResource(R.string.settings_title_ai_memory)
                                SettingsPage.AiEmbedding -> stringResource(R.string.settings_title_ai_embedding)
                                SettingsPage.AiTasks -> stringResource(R.string.settings_title_ai_tasks)
                                SettingsPage.AiSearch -> stringResource(R.string.settings_title_ai_search)
                                SettingsPage.AiPermissions -> stringResource(R.string.settings_title_ai_permissions)
                                SettingsPage.Plugins -> stringResource(R.string.settings_title_plugins)
                                SettingsPage.AiMemoryList -> stringResource(R.string.ai_memory_manage)
                                SettingsPage.AiKnowledgeList -> stringResource(R.string.ai_knowledge_manage)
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
                        AudioPlaybackSettings(
                            gains = eqGains,
                            onOpenEqualizer = { currentPage = SettingsPage.Equalizer },
                        )
                    SettingsPage.Equalizer ->
                        EqualizerPage(
                            gains = eqGains,
                            onCommit = { index, value -> AudioSettings.setBandGainDb(context, index, value) },
                            onReset = {
                                for (index in eqGains.indices) {
                                    eqGains[index] = 0f
                                    AudioSettings.setBandGainDb(context, index, 0f)
                                }
                            },
                        )
                    SettingsPage.Ai ->
                        AiSettings(
                            onOpenProviders = { currentPage = SettingsPage.AiProviders },
                            onOpenPersonas = { currentPage = SettingsPage.AiPersonas },
                            onOpenMemory = { currentPage = SettingsPage.AiMemory },
                            onOpenEmbedding = { currentPage = SettingsPage.AiEmbedding },
                            onOpenTasks = { currentPage = SettingsPage.AiTasks },
                            onOpenSearch = { currentPage = SettingsPage.AiSearch },
                            onOpenPermissions = { currentPage = SettingsPage.AiPermissions },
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
                    SettingsPage.Plugins -> PluginsSettings()
                    SettingsPage.AiMemoryList -> AiMemoryListScreen()
                    SettingsPage.AiKnowledgeList -> AiKnowledgeListScreen()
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
                Spacer(Modifier.height(PjmSpacing.Small))
                Text(stringResource(R.string.dialog_msg_auth_steps), style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(PjmSpacing.Small))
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
                Spacer(Modifier.height(PjmSpacing.ScreenGutter))
                Text(stringResource(R.string.label_random_mode), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(PjmSpacing.Small))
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
                Spacer(Modifier.height(PjmSpacing.Tight))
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
                Spacer(Modifier.height(PjmSpacing.ScreenGutter))
                Text(stringResource(R.string.label_random_count), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(PjmSpacing.Small))
                // 常用数量快捷选择：横向可滚动，避免 UI 缩放或窄屏时 chips 溢出挤压
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(PjmSpacing.Small),
                ) {
                    listOf(5, 10, 20, 50).forEach { n ->
                        PjmChip(
                            selected = count == n,
                            onClick = { count = n },
                            label = stringResource(R.string.label_unit_count, n),
                        )
                    }
                }
                Spacer(Modifier.height(PjmSpacing.Normal))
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

    // 检查更新：一个弹窗贯穿「检查中 → 结果」两个阶段。
    // 检查未结束时结果到达只更新状态，不再自动弹窗。
    if (showUpdateDialog) {
        UpdateCheckDialog(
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
    }

    // 应用内下载进度
    updateDownloadProgress?.let { progress ->
        UpdateDownloadProgressDialog(progress = progress)
    }

    // 下载失败/安装引导
    updateDownloadMessage?.let { err ->
        UpdateDownloadFailedDialog(message = err)
    }

    integrityFailureRes?.let { res ->
        IntegrityFailedDialog(message = stringResource(res), onDismiss = { integrityFailureRes = null })
    }
    integrityResults?.let { results ->
        IntegrityResultDialog(
            results = results,
            onRepair = {
                integrityResults = null
                settingsViewModel.repairAndRecheckIntegrity { outcome ->
                    when (outcome) {
                        is RepairOutcome.Done -> {
                            integrityFailureRes = null
                            integrityResults = outcome.results
                        }
                        // 两种没跑成要分开说：用户据此决定是「等一会儿再点」
                        // 还是「换个办法（看日志 / 腾空间）」，混成一句只能反复点。
                        RepairOutcome.Failed -> integrityFailureRes = R.string.msg_integrity_repair_failed
                        RepairOutcome.CheckFailed -> integrityFailureRes = R.string.msg_integrity_failed
                    }
                }
            },
            onComputeFingerprints = {
                integrityResults = null
                settingsViewModel.computeMissingHashes { ok, failed ->
                    notifyFingerprintsComputed(context, ok, failed)
                    // 补完立刻重查：让用户直接看到「还有多少没覆盖」，
                    // 而不是自己去再点一次「检查完整性」。
                    settingsViewModel.checkIntegrity { recheck ->
                        if (recheck == null) {
                            integrityFailureRes = R.string.msg_integrity_failed
                        } else {
                            integrityFailureRes = null
                            integrityResults = recheck
                        }
                    }
                }
            },
            onDismiss = { integrityResults = null },
        )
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
