package com.dhhxfggg.pjm.ui.viewmodel

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dhhxfggg.pjm.data.db.FileDao
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.data.model.Settings
import com.dhhxfggg.pjm.data.repository.FileRepository
import com.dhhxfggg.pjm.domain.shizuku.ShizukuBridge
import com.dhhxfggg.pjm.domain.util.*
import com.dhhxfggg.pjm.ui.navigation.NavTab
import com.dhhxfggg.pjm.ui.navigation.NavTabPolicy
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * 随机抽取图片后的处理方式。
 */
enum class RandomShareMode {
    /** 打包成单个 `.pjm` 容器存入 PJM 库（好友解开后得到盲盒） */
    PACKAGE_PJM,

    /** 直接把抽取到的源图片交给系统分享（不打包、不改字节） */
    DIRECT_FILES,
}

/**
 * 设置页的界面状态。
 */
@Immutable
data class SettingsUiState(
    val settings: Settings.AppSettings = Settings.AppSettings(),
    val isInitialized: Boolean = false,
    val duplicateFiles: List<DuplicateGroup>? = null,
    val biliItems: List<BiliBridge.BiliCacheItem>? = null,
    val isScanningBili: Boolean = false,
    val biliMergedVideos: List<BiliBridge.MergedVideoItem>? = null,
    val isScanningBiliMerged: Boolean = false,
    val shizukuState: ShizukuBridge.AuthState = ShizukuBridge.AuthState.NotInstalled,
    val isShizukuServiceReady: Boolean = false,
)

private const val TAG = "SettingsViewModel"

/**
 * 设置页的 ViewModel：设置项读写与 uiState 组装。
 *
 * 职责边界（各类专项任务已拆出，避免单类无限膨胀）：
 * - Bilibili 缓存扫描 / 合并 / 导入 → [BiliSettingsController]
 * - 查重 / 删除重复 / 重建索引 / 完整性校验 → [CabinetMaintenanceController]
 * - 随机抽取图片（打包成 .pjm / 直发源文件） → [RandomPickController]
 *
 * 本类只保留设置项读写、uiState 组装，以及对上述三个控制器的门面转发
 * （转发的方法名与参数保持不变，UI 侧无需改动）。
 */
@HiltViewModel
class SettingsViewModel
    @Inject
    constructor(
        private val app: Application,
        private val settingsManager: SettingsManager,
        private val repository: FileRepository,
        private val fileDao: FileDao,
    ) : AndroidViewModel(app) {
        private val _isInitialized = MutableStateFlow(value = false)

        /**
         * 设置的**始终有订阅者**快照（#150）。
         *
         * uiState 用的是 WhileSubscribed(5_000)：没有订阅者时 .value 可能还是初始的
         * SettingsUiState()（全默认值）。后台触发的 B 站扫描/导入若读它，
         // 就会按默认设置执行，与用户实际配置不一致。
         * 这份快照用 Eagerly 启动，始终反映真实设置。
         */
        private val realSettings: StateFlow<Settings.AppSettings> =
            settingsManager.settings
                .stateIn(
                    scope = viewModelScope,
                    started = SharingStarted.Eagerly,
                    initialValue = Settings.AppSettings(),
                )

        // 长任务：独占进度条、跑在 IO 线程池、需要处理取消，与设置项读写不是一个关注点
        private val maintenance: CabinetMaintenanceController by lazy {
            CabinetMaintenanceController(
                app = app,
                fileDao = fileDao,
                repository = repository,
                scope = viewModelScope,
            )
        }

        // 随机抽取：只读数据库并打包或分享，不碰设置项
        private val randomPick: RandomPickController by lazy {
            RandomPickController(app = app, fileDao = fileDao, scope = viewModelScope)
        }

        // Bilibili 相关职责委托独立控制器；懒加载是因为它需要 uiState 初始化后才能提供 settings 读取器
        private val biliController: BiliSettingsController by lazy {
            BiliSettingsController(
                app = app,
                fileDao = fileDao,
                scope = viewModelScope,
                // 直接读 SettingsManager 的真实值（#150）：
                // uiState 是 WhileSubscribed(5_000) 的 stateIn，没有订阅者时
                // .value 可能还是初始的 SettingsUiState()（全默认值）。
                // 后台触发的 B 站扫描/导入会按默认设置执行，与用户实际配置不一致。
                // 用 stateIn 单独保一份「始终有订阅者」的快照，读取时无需挂起。
                settingsProvider = { realSettings.value },
            )
        }

        val uiState: StateFlow<SettingsUiState> =
            combine(
                settingsManager.settings,
                _isInitialized,
                maintenance.duplicateFiles,
                biliController.biliItems,
                biliController.isScanningBili,
                biliController.biliMergedVideos,
                biliController.isScanningBiliMerged,
                ShizukuBridge.authState,
                ShizukuBridge.serviceReady,
            ) { values: Array<Any?> ->
                SettingsUiState(
                    settings = values[0] as Settings.AppSettings,
                    isInitialized = values[1] as Boolean,
                    duplicateFiles = values[2] as List<DuplicateGroup>?,
                    biliItems = values[3] as List<BiliBridge.BiliCacheItem>?,
                    isScanningBili = values[4] as Boolean,
                    biliMergedVideos = values[5] as List<BiliBridge.MergedVideoItem>?,
                    isScanningBiliMerged = values[6] as Boolean,
                    shizukuState = values[7] as ShizukuBridge.AuthState,
                    isShizukuServiceReady = values[8] as Boolean,
                )
            }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000),
                initialValue = SettingsUiState(),
            )

        init {
            viewModelScope.launch {
                // 读取失败不能当成「初始化完成」：设置流已带 .catch（见 SettingsManager），
                // 这里再兜一层，保证任何异常下 _isInitialized 都会被置位，
                // 否则界面会永远停在加载态。
                runCatching { settingsManager.settings.first() }
                    .onFailure { e ->
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        PjmLogger.e(TAG, "读取设置失败", e as? Exception)
                        _settingsError.value = e.message ?: "设置读取失败"
                    }
                _isInitialized.value = true
            }
        }

        fun toggleViewMode() {
            val currentSettings = uiState.value.settings
            val nextMode = if (currentSettings.fileViewMode == "grid") "list" else "grid"
            updateSetting(Settings.KEY_FILE_VIEW_MODE, nextMode)
        }

        // ---------------- 门面转发：库维护 ----------------

        /** 查重（单任务、单进度条、分阶段着色），实现见 [CabinetMaintenanceController.scanForDuplicates] */
        fun scanForDuplicates() = maintenance.scanForDuplicates()

        /** 重建索引 */
        fun syncDatabase() = maintenance.syncDatabase()

        fun clearDuplicateState() = maintenance.clearDuplicateState()

        fun performDeleteDuplicates(entities: List<FileEntity>) = maintenance.performDeleteDuplicates(entities)

        fun checkIntegrity(onResult: (Map<String, List<FileEntity>>?) -> Unit) = maintenance.checkIntegrity(onResult)

        /**
         * 完整性自检发现问题后的「修复」：重建索引 **并自动重新校验**。
         *
         * ### 为什么需要这个组合动作
         * 旧实现里弹窗的「立即修复」直接调 [syncDatabase]，用户点完就什么都不发生了：
         * 重建索引只修「库里登记的文件与磁盘不一致」这一类问题（文件其实还在，
         * 只是索引丢了），它**修不了文件真的丢了**的情况 —— 而后者才是用户看到
         * 「N 个文件缺失」时的第一反应。点一次按钮、界面无变化，用户只能猜。
         *
         * 现在：修完自动再查一次，把「还剩多少问题」如实报回来。修不好的继续显示，
         * 让用户知道这是重建索引解决不了的（文件确实不在了，需要重新导入）。
         *
         * @param onResult 重新校验的结果；null 表示校验没跑成（任务占用/读取失败）
         */
        fun repairAndRecheckIntegrity(onResult: (Map<String, List<FileEntity>>?) -> Unit) {
            maintenance.syncDatabaseThenRecheck(onResult)
        }

        /**
         * 给「未校验」的条目补算 MD5 指纹，让它们下次能真正参与完整性比对。
         *
         * 没有这个动作时，用户看到「N 个条目未参与比对」只能干看着 ——
         * 界面只给一句话，连按钮都没有，等于「报告了问题但没有解法」。
         */
        fun computeMissingHashes(onDone: (ok: Int, failed: Int) -> Unit) = maintenance.computeMissingHashes(onDone)

        // ---------------- 门面转发：随机抽取 ----------------

        /** 随机抽图并打包成 .pjm，见 [RandomPickController.randomPickAndEncrypt] */
        fun randomPickAndEncrypt(
            count: Int,
            onDone: (Boolean) -> Unit = {},
        ) = randomPick.randomPickAndEncrypt(count, onDone)

        /** 随机抽图并直接分享源文件，见 [RandomPickController.randomPickForDirectShare] */
        fun randomPickForDirectShare(
            count: Int,
            onPicked: (RandomPickResult) -> Unit = {},
        ) = randomPick.randomPickForDirectShare(count, onPicked)

        // ---------------- 门面转发：Bilibili ----------------

        fun scanBiliCache(rootUri: Uri) {
            biliController.scanBiliCache(rootUri)
        }

        fun clearBiliState() {
            biliController.clearBiliState()
        }

        fun scanBiliMerged(rootUri: Uri) {
            biliController.scanBiliMerged(rootUri)
        }

        fun clearBiliMergedState() {
            biliController.clearBiliMergedState()
        }

        fun importBiliMergedVideos(items: List<BiliBridge.MergedVideoItem>) {
            biliController.importBiliMergedVideos(items)
        }

        fun importBiliItems(items: List<BiliBridge.BiliCacheItem>) {
            biliController.importBiliItems(items)
        }

        // ---------------- 设置项 ----------------

        /**
         * 设置写入失败（DataStore 抛 IOException 等）时的一次性提示。
         *
         * viewModelScope 没有全局 CoroutineExceptionHandler：不接住的话，
         * 磁盘满 / DataStore 文件损坏这类完全与用户操作无关的异常会直接闪退，
         * 用户看到的是「改个设置就崩」。
         */
        private val _settingsError = MutableStateFlow<String?>(null)
        val settingsError: StateFlow<String?> = _settingsError.asStateFlow()

        fun consumeSettingsError() {
            _settingsError.value = null
        }

        /**
         * 报告「这项设置没落库」。
         *
         * 覆盖两种情况（#151）：
         *  - key 不认识（新增设置项时漏写分支）；
         *  - key 认识但**类型不匹配**（比如给布尔项传了字符串）。
         *
         * 旧实现里类型不匹配只会让该分支「什么都不做」：
         * 界面上表现为「开关点了没反应」，而调用方根本无从判断是哪一类问题。
         * 现在两者都显式报出来。
         */
        private fun reportSettingProblem(key: String) {
            PjmLogger.e(TAG, "未知设置项或类型不匹配，未落库: $key")
            _settingsError.value = "未知设置项：$key"
        }

        fun updateSetting(
            key: String,
            value: Any?,
        ) {
            viewModelScope.launch {
                runCatching {
                    when (key) {
                        Settings.KEY_CUSTOM_BACKGROUND_ENABLED ->
                            if (value is Boolean) {
                                settingsManager.updateBooleanSetting(
                                    SettingsManager.KEY_CUSTOM_BACKGROUND_ENABLED,
                                    value,
                                )
                            } else {
                                reportSettingProblem(key)
                            }
                        Settings.KEY_AUTO_DELETE_ORIGINAL ->
                            if (value is Boolean) {
                                settingsManager.updateBooleanSetting(
                                    SettingsManager.KEY_AUTO_DELETE_ORIGINAL,
                                    value,
                                )
                            } else {
                                reportSettingProblem(key)
                            }
                        Settings.KEY_THEME ->
                            if (value == null ||
                                value is String
                            ) {
                                settingsManager.updateStringSetting(SettingsManager.KEY_THEME, value as? String)
                            } else {
                                reportSettingProblem(key)
                            }
                        Settings.KEY_DYNAMIC_COLOR ->
                            if (value is Boolean) {
                                settingsManager.updateBooleanSetting(
                                    SettingsManager.KEY_DYNAMIC_COLOR,
                                    value,
                                )
                            } else {
                                reportSettingProblem(key)
                            }
                        Settings.KEY_CUSTOM_BACKGROUND_URI ->
                            if (value == null ||
                                value is String
                            ) {
                                settingsManager.updateStringSetting(SettingsManager.KEY_CUSTOM_BACKGROUND_URI, value as? String)
                            } else {
                                reportSettingProblem(key)
                            }
                        Settings.KEY_FILE_VIEW_MODE ->
                            if (value == null ||
                                value is String
                            ) {
                                settingsManager.updateStringSetting(SettingsManager.KEY_FILE_VIEW_MODE, value as? String)
                            } else {
                                reportSettingProblem(key)
                            }
                        Settings.KEY_GRID_SPAN_COUNT ->
                            if (value is Int) {
                                settingsManager.updateIntSetting(
                                    SettingsManager.KEY_GRID_SPAN_COUNT,
                                    value,
                                )
                            } else {
                                reportSettingProblem(key)
                            }
                        Settings.KEY_ARCHIVE_AUTO_EXTRACTION ->
                            if (value is Boolean) {
                                settingsManager.updateBooleanSetting(
                                    SettingsManager.KEY_ARCHIVE_AUTO_EXTRACTION,
                                    value,
                                )
                            } else {
                                reportSettingProblem(key)
                            }
                        Settings.KEY_BACKGROUND_OPACITY ->
                            if (value is Float) {
                                settingsManager.updateFloatSetting(
                                    SettingsManager.KEY_BACKGROUND_OPACITY,
                                    value,
                                )
                            } else {
                                reportSettingProblem(key)
                            }
                        Settings.KEY_GLOBAL_UI_SCALE ->
                            if (value is Float) {
                                settingsManager.updateFloatSetting(
                                    SettingsManager.KEY_GLOBAL_UI_SCALE,
                                    value,
                                )
                            } else {
                                reportSettingProblem(key)
                            }
                        Settings.KEY_BILI_ROOT_URI ->
                            if (value == null ||
                                value is String
                            ) {
                                settingsManager.updateStringSetting(SettingsManager.KEY_BILI_ROOT_URI, value as? String)
                            } else {
                                reportSettingProblem(key)
                            }
                        Settings.KEY_BILI_AUTO_DELETE ->
                            if (value is Boolean) {
                                settingsManager.updateBooleanSetting(
                                    SettingsManager.KEY_BILI_AUTO_DELETE,
                                    value,
                                )
                            } else {
                                reportSettingProblem(key)
                            }
                        Settings.KEY_BILI_MERGED_AUTO_DELETE ->
                            if (value is Boolean) {
                                settingsManager.updateBooleanSetting(
                                    SettingsManager.KEY_BILI_MERGED_AUTO_DELETE,
                                    value,
                                )
                            } else {
                                reportSettingProblem(key)
                            }
                        Settings.KEY_DISCOVERY_DEFAULT_MODE ->
                            if (value == null || value is String) {
                                settingsManager.updateStringSetting(SettingsManager.KEY_DISCOVERY_DEFAULT_MODE, value as? String)
                            } else {
                                reportSettingProblem(key)
                            }
                        Settings.KEY_COVER_ENABLED ->
                            if (value is Boolean) {
                                settingsManager.updateBooleanSetting(
                                    SettingsManager.KEY_COVER_ENABLED,
                                    value,
                                )
                            } else {
                                reportSettingProblem(key)
                            }
                        Settings.KEY_COVER_REFRESH ->
                            if (value == null || value is String) {
                                settingsManager.updateStringSetting(SettingsManager.KEY_COVER_REFRESH, value as? String)
                            } else {
                                reportSettingProblem(key)
                            }
                        // 每个分支都必须真正落库：漏掉一个分支时，开关点下去没有任何写入，表现为「关闭失败」
                        Settings.KEY_PREDICTIVE_BACK ->
                            if (value is Boolean) {
                                settingsManager.updateBooleanSetting(
                                    SettingsManager.KEY_PREDICTIVE_BACK,
                                    value,
                                )
                            } else {
                                reportSettingProblem(key)
                            }
                        Settings.KEY_HIDDEN_NAV_TABS ->
                            if (value is Collection<*>) {
                                // 只有被允许收起的页签才会落库：主页由 NavTabPolicy 钉死，
                                // 这里再挡一层，防止以后 UI 出错把主页也写进隐藏集合。
                                val ids =
                                    value
                                        .mapNotNull { it as? String }
                                        .filter { id -> NavTab.ofId(id)?.let { it !in NavTabPolicy.PINNED } == true }
                                        .distinct()
                                        .sorted()
                                settingsManager.updateStringSetting(
                                    SettingsManager.KEY_HIDDEN_NAV_TABS,
                                    ids.joinToString(","),
                                )
                            } else {
                                reportSettingProblem(key)
                            }
                        else -> reportSettingProblem(key)
                    }
                }.onFailure { e ->
                    // runCatching 会连 CancellationException 一起抓。
                    // viewModelScope 被取消（页面销毁 / Hilt 清理）时若当成写入失败，
                    // 会记一条假日志、还可能给已销毁的界面弹一条莫名的 Toast，
                    // 并且吞掉取消异常破坏结构化并发。必须原样抛出。
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    PjmLogger.e(TAG, "设置写入失败: " + key, e as? Exception)
                    _settingsError.value = e.message ?: "设置保存失败"
                }
            }
        }

        /**
         * 恢复出厂设置。
         *
         * @param onDone 真正的终态回调：true=成功，false=失败。
         *   旧实现是「立即返回 + 后台协程」，调用方拿不到成败，只能无条件弹「已重置」，
         *   失败时用户会先看到成功提示、再看到失败提示，两个 Toast 打架。
         */
        fun resetAllSettings(onDone: (Boolean) -> Unit = {}) {
            viewModelScope.launch {
                val ok =
                    runCatching { settingsManager.resetAllSettings() }
                        .onFailure { e ->
                            if (e is kotlinx.coroutines.CancellationException) throw e
                            PjmLogger.e(TAG, "恢复出厂设置失败", e as? Exception)
                            _settingsError.value = e.message ?: "设置重置失败"
                        }.isSuccess
                onDone(ok)
            }
        }

        companion object {
            /**
             * 随机抽取数量上限；唯一定义在 [RandomPickController]。
             */
            const val MAX_RANDOM_PICK = RandomPickController.MAX_RANDOM_PICK
        }
    }
