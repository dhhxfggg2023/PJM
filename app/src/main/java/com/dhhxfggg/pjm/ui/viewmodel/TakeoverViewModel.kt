package com.dhhxfggg.pjm.ui.viewmodel

import android.app.Application
import android.content.Intent
import android.content.pm.ApplicationInfo
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dhhxfggg.pjm.data.db.ManagedAppDao
import com.dhhxfggg.pjm.data.db.TakeoverJobDao
import com.dhhxfggg.pjm.data.model.ManagedAppEntity
import com.dhhxfggg.pjm.data.model.TakeoverStatus
import com.dhhxfggg.pjm.domain.service.TakeoverPrefs
import com.dhhxfggg.pjm.domain.service.TakeoverStarter
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.domain.util.PjmLogger
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * 可被接管的应用（只用于选择列表，不落库）。
 *
 * 图标不放在这里：一百多个应用的图标一次性全解码会白占几十 MB 内存，
 * 由 UI 按行懒加载（见 TakeoverSettings 的 AppIcon）。
 */
data class InstalledApp(
    val packageName: String,
    val label: String,
)

/**
 * 「应用接管」页面的状态与动作。
 *
 * 与 [SettingsViewModel] 分开：接管有自己的一张表、一个常驻服务与两种失败计数，
 * 塞进设置页的大 StateFlow 只会让 combine 越堆越长。
 */
@HiltViewModel
class TakeoverViewModel
    @Inject
    constructor(
        private val app: Application,
        private val managedAppDao: ManagedAppDao,
        private val takeoverJobDao: TakeoverJobDao,
    ) : AndroidViewModel(app) {
        /** 总开关状态：关闭时不驻留后台、不申请电池/自启动权限 */
        private val _enabled = MutableStateFlow(TakeoverPrefs.isEnabled(app))
        val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

        /**
         * 已接管的应用。列表非空不等于正在接管，还需要总开关打开。
         */
        val managedApps: StateFlow<List<ManagedAppEntity>> =
            managedAppDao
                .observeAll()
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

        /** 已入库但原文件没删掉 —— 必须让用户看到，并去通知里重试 */
        val deleteFailures: StateFlow<Int> =
            takeoverJobDao
                .observeCountByStatus(TakeoverStatus.DELETE_FAILED)
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

        /** 入库失败（原文件仍在相册，没有数据丢失） */
        val importFailures: StateFlow<Int> =
            takeoverJobDao
                .observeCountByStatus(TakeoverStatus.IMPORT_FAILED)
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

        /**
         * 读出可添加的应用：桌面能启动、非系统应用（系统应用被更新后也算）。
         *
         * 定义为 suspend，由 UI 用 produceState 或 LaunchedEffect 触发：
         * 组合期直接查 PackageManager 会在进入页面时卡住一帧，应用越多越明显。
         */
        suspend fun loadInstalledUserApps(): List<InstalledApp> =
            withContext(Dispatchers.IO) {
                val packageManager = app.packageManager
                val intent =
                    Intent(Intent.ACTION_MAIN).apply {
                        addCategory(Intent.CATEGORY_LAUNCHER)
                    }
                runCatching {
                    packageManager
                        .queryIntentActivities(intent, 0)
                        .mapNotNull { resolved ->
                            val info: ApplicationInfo = resolved.activityInfo?.applicationInfo ?: return@mapNotNull null
                            val isSystem = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                            val isUpdatedSystem = (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
                            if (isSystem && !isUpdatedSystem) return@mapNotNull null
                            if (info.packageName == app.packageName) return@mapNotNull null
                            InstalledApp(
                                packageName = info.packageName,
                                label = runCatching { info.loadLabel(packageManager).toString() }.getOrDefault(info.packageName),
                            )
                        }.distinctBy { it.packageName }
                        .sortedBy { it.label.lowercase() }
                }.getOrElse { e ->
                    // 取消不是失败：吞掉 CancellationException 会破坏结构化并发
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    PjmLogger.w("TakeoverViewModel", "读取已安装应用失败: ${e.message}")
                    emptyList()
                }
            }

        fun setEnabled(value: Boolean) {
            if (_enabled.value == value) return
            TakeoverPrefs.setEnabled(app, value)
            _enabled.value = value
            PjmLogger.i("TakeoverViewModel", if (value) "接管总开关：开启" else "接管总开关：关闭")
            viewModelScope.launch {
                if (value) {
                    val count = managedAppDao.count()
                    if (count > 0) TakeoverStarter.start(app, count)
                } else {
                    TakeoverStarter.stop(app)
                }
            }
        }

        fun addApp(
            packageName: String,
            displayName: String,
        ) {
            viewModelScope.launch {
                managedAppDao.upsert(ManagedAppEntity(packageName = packageName, displayName = displayName))
                val count = managedAppDao.count()
                // 第一个应用加入时启动观察者服务（已在跑时 start 是幂等的）。
                // 不在这里自动弹电池优化/存储权限：权限引导在接管页以状态卡呈现，由用户点击再申请。
                TakeoverStarter.start(app, count)
                PjmLogger.i("TakeoverViewModel", "开始接管: $packageName")
            }
        }

        fun removeApp(packageName: String) {
            viewModelScope.launch {
                managedAppDao.delete(packageName)
                val remaining = managedAppDao.count()
                TakeoverPrefs.setManagedCount(app, remaining)
                if (remaining == 0) {
                    // 列表为空就没有观察的意义，进程内观察者随之停止
                    TakeoverStarter.stop(app)
                }
                PjmLogger.i("TakeoverViewModel", "取消接管: $packageName")
            }
        }

        /**
         * 后台状态快照：界面据此显示运行状态，用户不必猜开关有没有生效。
         */
        data class BackgroundStatus(
            val lastScanAt: Long,
            val gapCount: Int,
            val lastGapAt: Long,
            val lastGapMs: Long,
        )

        fun backgroundStatus(): BackgroundStatus =
            BackgroundStatus(
                lastScanAt = TakeoverPrefs.lastScanAt(app),
                gapCount = TakeoverPrefs.backgroundGapCount(app),
                lastGapAt = TakeoverPrefs.lastBackgroundGapAt(app),
                lastGapMs = TakeoverPrefs.lastBackgroundGapMs(app),
            )

        /**
         * 用户在系统授权框里删掉原文件后，把账本里对应的 DELETE_FAILED 行改回 IMPORTED。
         *
         * 不清这一步的话，设置页会一直显示「N 个文件删不掉」，直到 7 天后被
         * pruneFinished 清掉 —— 用户明明已经删了，界面却说没删，是最典型的误导。
         * 只改 DELETE_FAILED 行（状态过滤在 SQL 里），其它状态不受影响。
         */
        fun markDeletesResolved(uris: List<android.net.Uri>) {
            if (uris.isEmpty()) return
            viewModelScope.launch {
                // viewModelScope 没有全局 CoroutineExceptionHandler：DB 异常冒出去就是闪退
                runCatching {
                    // 用与接管/分享完全相同的键规则（FileUtils.takeoverKey）：
                    // 账本主键是「file:// + 绝对路径」，取不到路径时才退回 uri 字符串。
                    // 自己拼字符串会在前缀与规范化上出错，导致回写命不中任何行。
                    val keys =
                        withContext(Dispatchers.IO) {
                            // 账本键可能是 file:// 路径（媒体通道的 canonicalKey），也可能是原始 content:// 字符串。
                            // 原文件被系统删除后 _data 往往查不到，takeoverKey 只会退回 content://，
                            // 对不上以 file:// 登记的行 —— 所以两种形式都带上，命中的就是同一个文件。
                            uris
                                .flatMap { uri ->
                                    val derived = FileUtils.takeoverKey(app, uri)
                                    if (derived == uri.toString()) listOf(derived) else listOf(derived, uri.toString())
                                }.distinct()
                        }
                    if (keys.isNotEmpty()) {
                        takeoverJobDao.updateStatusByUris(
                            uris = keys,
                            fromStatus = TakeoverStatus.DELETE_FAILED,
                            status = TakeoverStatus.IMPORTED,
                        )
                    }
                }.onFailure { e ->
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    PjmLogger.e("TakeoverViewModel", "回写删除结果失败", e as? Exception)
                }
            }
        }

        fun clearFailureRecords() {
            viewModelScope.launch {
                // viewModelScope 没有全局 CoroutineExceptionHandler：
                // DB 异常（磁盘满、WAL 写失败）冒出去就是用户可见的闪退。
                runCatching {
                    takeoverJobDao.clearByStatus(
                        listOf(TakeoverStatus.DELETE_FAILED, TakeoverStatus.IMPORT_FAILED),
                    )
                }.onFailure { e ->
                    // 取消不是失败：runCatching 会连 CancellationException 一起抓，必须抛出
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    PjmLogger.e("TakeoverViewModel", "清除失败记录失败", e as? Exception)
                }
            }
        }

        /** 用户点击「立即重试」：把 IMPORT_FAILED 行复位为 PENDING 并立刻触发一轮扫描。 */
        fun retryFailedImports() {
            viewModelScope.launch {
                runCatching {
                    withContext(Dispatchers.IO) {
                        takeoverJobDao.resetImportFailuresToPending(TakeoverStatus.IMPORT_FAILED, TakeoverStatus.PENDING)
                        TakeoverPrefs.markScan(app)
                    }
                    TakeoverStarter.start(app)
                }.onFailure { e ->
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    PjmLogger.e("TakeoverViewModel", "重试入库失败记录时出错", e as? Exception)
                }
            }
        }
    }
