package com.dhhxfggg.pjm.ui.viewmodel

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.data.repository.FileRepository
import com.dhhxfggg.pjm.domain.transfer.PcFolder
import com.dhhxfggg.pjm.domain.transfer.PcLinkClient
import com.dhhxfggg.pjm.domain.transfer.PcTask
import com.dhhxfggg.pjm.domain.transfer.PushJobItem
import com.dhhxfggg.pjm.domain.transfer.PushResumeFilter
import com.dhhxfggg.pjm.domain.transfer.TransferErrorKind
import com.dhhxfggg.pjm.domain.transfer.TransferErrorPolicy
import com.dhhxfggg.pjm.domain.transfer.TransferIdentityStore
import com.dhhxfggg.pjm.domain.transfer.TransferPushRunner
import com.dhhxfggg.pjm.domain.transfer.TransferServerRuntime
import com.dhhxfggg.pjm.domain.transfer.TransferUploadException
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.CabinetPaths
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.domain.util.PjmLogger
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import javax.inject.Inject

/**
 * 本批推送失败的单个文件。
 *
 * 带 [entity] 是为了在「失败文件」弹窗里给图片和视频显示缩略图 —— 只给文件名，
 * 用户无法判断失败的是哪一张；文本等出不了缩略图的类型只显示文件名与原因。
 */
data class TransferFailedItem(
    val name: String,
    val reason: String,
    val entity: FileEntity?,
)

data class TransferUiState(
    val serverRunning: Boolean = false,
    val starting: Boolean = false,
    val port: Int = 0,
    val pcOnline: Boolean = false,
    val pcRoot: String = "",
    val pcFs: String = "",
    val pcFree: Long = 0L,
    val pcTotal: Long = 0L,
    val folders: List<PcFolder> = emptyList(),
    val selected: Set<String> = emptySet(),
    /** 库里出现过的入库日期，新的在前（yyyy-MM-dd） */
    val dates: List<String> = emptyList(),
    /** 每个日期对应多少条记录，用于日期列表右侧的数量 */
    val dateCounts: Map<String, Int> = emptyMap(),
    /** 选中要传的日期；空 = 全部 */
    val selectedDates: Set<String> = emptySet(),
    val checking: Boolean = false,
    /** 电脑端回报的拉取任务状态（电脑上主动点「接收手机文件」时才用） */
    val task: PcTask? = null,
    /** 手机自己推送时本地算出来的进度：不依赖电脑端回报 */
    val push: PcTask? = null,
    /** 本批推送失败的文件（显示名 + 原因 + 库内实体，供弹窗显示缩略图） */
    val pushFailedItems: List<TransferFailedItem> = emptyList(),
    val importing: Boolean = false,
    /** 取回时用户点了「停止」：当前文件写完就退出，不再继续后面的文件 */
    val importCancelled: Boolean = false,
    val importDone: Int = 0,
    val importTotal: Int = 0,
    val importBytes: Long = 0L,
    val importSpeed: Long = 0L,
    /** 取回（电脑→手机）的总平均速度 */
    val importAvgSpeed: Long = 0L,
    val importError: String? = null,
    val message: String? = null,
)

/**
 * 「传到电脑」页：手机起服务（只绑回环地址），PC 工具经 adb 隧道连接。
 * 两个方向都由手机发起：发到电脑是手机逐个文件推给电脑（进度本地计算）；
 * 取回手机是手机直接拉取电脑上的文件夹。
 */
@HiltViewModel
class TransferViewModel
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val repository: FileRepository,
        private val runtime: TransferServerRuntime,
    ) : ViewModel() {
        // 短时间连点只保留最后一条提示，否则 Toast 会排队连弹好几次
        // 「这个文件电脑上有没有」只由电脑端判断：它先查自己的账本 .pjm-push.tsv，
        // 再 stat 磁盘确认文件确实在，两者都对才回 skipped:true。
        // 手机端不能先用本地 pushed 集合预筛：换接收目录、换电脑或重装工具后该集合会全部失效，
        // 文件被静默跳过，新目录里永远收不齐，界面却显示「全部传完」。
        // 因此每个文件都发出去，由接收方裁决。

        @Volatile
        private var pushCancel = false

        /** 「从电脑取回」的取消标志：与 pushCancel 对称，按批重置 */
        @Volatile
        private var importCancel = false

        private val _state = MutableStateFlow(TransferUiState())
        val state: StateFlow<TransferUiState> = _state.asStateFlow()

        // 独立小映射文件：只记「本版本之后取回落盘的文件 → 原始上传身份」，旧文件查不到则回退历史规则
        private val identityStore: TransferIdentityStore by lazy {
            TransferIdentityStore(File(context.filesDir, "pjm_transfer_ids.properties"))
        }

        /** 未完成取回的分片目录：位于隐藏子目录，全量同步只扫各分类顶层 isFile，绝不会把它收进索引 */
        private val downloadPartsDir: File by lazy {
            File(CabinetPaths.cabinetRoot(context), ".transfer-tmp").apply { mkdirs() }
        }

        init {
            viewModelScope.launch {
                runtime.state.collect { current ->
                    val latest = _state.value
                    _state.value =
                        latest.copy(
                            serverRunning = current.running,
                            starting = current.starting,
                            port = current.port,
                            pcOnline = current.pcOnline,
                            pcRoot = current.pcRoot,
                            pcFs = current.pcFs,
                            pcFree = current.pcFree,
                            pcTotal = current.pcTotal,
                            folders = current.folders,
                            task = current.task,
                            checking = current.checking,
                            // 电脑端目录变了时，已勾选但已不存在的 key 立即失效；
                            // 保留有效项，避免轮询每 1.2s 清空用户的选择。
                            selected =
                                latest.selected
                                    .filterTo(mutableSetOf()) { key -> current.folders.any { it.key == key } }
                                    .takeIf { it != latest.selected } ?: latest.selected,
                        )
                }
            }
        }

        fun toggleServer() {
            // 正在推送或取回时不能关服务：关掉会把进度和「停止」按钮一起抹掉，
            // 但协程仍在跑、已打开的流也会把当前文件传完。先让用户停止本批。
            if (_state.value.push?.active == true || _state.value.importing) {
                toast(context.getString(R.string.transfer_stop_before_close))
                return
            }
            val enable = !_state.value.serverRunning
            viewModelScope.launch {
                val error = runtime.setEnabled(enable)
                if (error != null) {
                    _state.value = _state.value.copy(message = error)
                    toast(error)
                } else {
                    _state.value = _state.value.copy(message = null)
                    if (enable) refreshDates()
                }
            }
        }

        /** 重新读一遍可选日期（入库后日期会变多，回页面时刷新） */
        fun refreshDates() {
            viewModelScope.launch {
                // 日期与文件清单必须一起刷新，只刷日期会让服务开启后新建的文件在 PC 端永远看不到
                runtime.refreshFiles()
                val groups = withContext(Dispatchers.IO) { runCatching { repository.getImportCountsByDay() }.getOrDefault(emptyList()) }
                // 日期列表走 importedDay 索引的 DISTINCT + DESC + LIMIT，不必为列名把全表分组结果排序；
                // 数量仍取自 groups（没有按日期求数量的 DAO 方法能替掉这次聚合）。
                // 聚合结果给的是整数入库日；电脑端目录名要 yyyy-MM-dd，在这里统一转换，
                // 免得 SQL 为了拼字符串再对每行求一次 date(...)，把索引让给热力图用
                val recentDays =
                    withContext(Dispatchers.IO) {
                        // 限制 40 天：跨年库全量去重会让按月分组的日期网格膨胀、刷新变慢。
                        runCatching { repository.getRecentImportDays(40) }.getOrDefault(emptyList())
                    }
                val list = recentDays.map { formatEpochDay(it.toLong()) }
                _state.value =
                    _state.value.copy(
                        dates = list,
                        dateCounts = groups.associate { formatEpochDay(it.epochDay.toLong()) to it.count },
                        selectedDates = _state.value.selectedDates.intersect(list.toSet()),
                        message = if (list.isEmpty()) context.getString(R.string.transfer_dates_all) else context.getString(R.string.transfer_dates_refreshed, list.size),
                    )
                toast(_state.value.message ?: "")
            }
        }

        /**
         * 立即弹一条提示：按钮点下去必须有即时反馈，不能只更新页面底部的状态文本。
         */
        private fun toast(text: String) {
            // 走应用内自绘提示条：系统 Toast 的字体与圆角不受主题控制。
            if (text.isNotBlank()) AppNoticeBus.info(title = text)
        }

        /** 手动测试与电脑端的连通性（「测试连接」按钮） */
        fun probe() {
            // 先同步置门禁再 launch，避免连点时在协程置位前重复发起探测。
            if (_state.value.checking) return
            _state.value = _state.value.copy(checking = true, message = context.getString(R.string.transfer_checking_connection))
            viewModelScope.launch {
                val message = runtime.probe()
                _state.value = _state.value.copy(message = message)
                toast(message)
            }
        }

        fun toggleDate(day: String) {
            val cur = _state.value.selectedDates
            _state.value = _state.value.copy(selectedDates = if (day in cur) cur - day else cur + day)
        }

        /**
         * 整月批量选中/取消：该月已全选则整月取消，否则整月补齐。
         * 逐个 toggleDate 会触发 N 次状态更新与重组，这里一次到位。
         */
        fun toggleDates(days: List<String>) {
            if (days.isEmpty()) return
            val cur = _state.value.selectedDates
            val allSelected = days.all { it in cur }
            _state.value =
                _state.value.copy(
                    selectedDates = if (allSelected) cur - days.toSet() else cur + days,
                )
        }

        fun clearDates() {
            _state.value = _state.value.copy(selectedDates = emptySet())
        }

        /**
         * 发到电脑：手机自己把文件推过去。
         *
         * 进度、速度与剩余数量全部在手机本地计算：传输速度取决于手机读盘与 USB 隧道，
         * 不应等电脑端回报任务状态才知道走到哪一步。
         */
        fun startPush(dates: List<String>) {
            val snapshot = _state.value
            if (snapshot.checking || snapshot.push?.active == true) return
            if (snapshot.importing) return refuseWhileBusy(snapshot)
            // 先同步置门禁再 launch：否则慢网连点时两次调用都在协程里才置 checking，
            // 窗口期内会启动两个推送协程，同一批文件被上传两遍。
            _state.value = snapshot.copy(checking = true, message = context.getString(R.string.transfer_checking_pc))
            runtime.markActivity(true)
            viewModelScope
                .launch {
                    _state.value = _state.value.copy(checking = true, message = context.getString(R.string.transfer_checking_pc))
                    val probe = withContext(Dispatchers.IO) { runtime.pcClient.state() }
                    if (probe == null) {
                        _state.value =
                            _state.value.copy(checking = false, pcOnline = false, push = null, message = context.getString(R.string.transfer_pc_unreachable))
                        return@launch
                    }
                    if (!probe.writable) {
                        _state.value =
                            _state.value.copy(checking = false, pcOnline = true, push = null, message = context.getString(R.string.transfer_pc_not_writable, probe.root))
                        return@launch
                    }
                    val fmt = PcLinkClient.DATE_FORMAT
                    val all =
                        withContext(Dispatchers.IO) {
                            CabinetManager.CATEGORIES.flatMap { category ->
                                runCatching { repository.getFilesByCategoryOnce(category) }.getOrDefault(emptyList())
                            }
                        }
                    val chosen = withContext(Dispatchers.IO) { PushResumeFilter.pending(runtime.pcClient, all, dates, identityStore) }
                    // 存在性与大小校验依赖磁盘 stat，同样在 IO 里一次性算好
                    val jobs =
                        chosen.map { entity ->
                            val stamp = entity.importedAt.takeIf { it > 0 } ?: entity.lastModified
                            PushJobItem(
                                entity = entity,
                                file = File(CabinetPaths.cabinetRoot(context), entity.relativePath),
                                day = fmt.format(java.util.Date(stamp)),
                                name = FileUtils.normalizedDisplayName(entity),
                                uuid = TransferIdentityStore.uuidForUpload(entity.relativePath, identityStore),
                            )
                        }
                    val planBytes = jobs.filter { it.file.exists() && it.file.length() == it.entity.size }.sumOf { it.file.length() }
                    val total = jobs.size
                    val missing = jobs.filter { !(it.file.exists() && it.file.isFile && it.file.length() == it.entity.size) }
                    val present = jobs.filterNot { missing.contains(it) }
                    var failed = missing.size
                    var skipped = 0
                    var done = 0
                    val failedItems = mutableListOf<TransferFailedItem>()
                    missing.forEach { failedItems.add(TransferFailedItem(it.name, context.getString(R.string.transfer_file_mismatch, it.name), it.entity)) }
                    pushCancel = false
                    _state.value =
                        _state.value.copy(
                            checking = false,
                            pcOnline = true,
                            message = context.getString(R.string.transfer_preparing, total, FileUtils.formatFileSize(planBytes)),
                            push = PcTask(active = true, done = 0, total = total, bytes = 0, speed = 0, skipped = 0, failed = 0, error = null),
                            pushFailedItems = emptyList(),
                        )
                    val batch =
                        TransferPushRunner.run(
                            items = present,
                            isCancelled = { pushCancel },
                            transferOne = { item, index, count, onSent ->
                                withContext(Dispatchers.IO) {
                                    runtime.pcClient.upload(item.entity.category, item.day, item.name, item.uuid, item.file, index, count, { pushCancel }, onSent)
                                }
                            },
                            onProgress = { d, t, b, sk, f, sp, avg, err ->
                                done = d + missing.size
                                skipped = sk
                                failed = f + missing.size
                                _state.value =
                                    _state.value.copy(
                                        push = PcTask(true, done, total, b, sp, skipped, failed, err, avg),
                                    )
                            },
                        )
                    val fatalMsg = batch.fatalError
                    failedItems.clear()
                    missing.forEach { failedItems.add(TransferFailedItem(it.name, context.getString(R.string.transfer_file_mismatch, it.name), it.entity)) }
                    batch.failed.forEach { failedItems.add(TransferFailedItem(it.item.name, it.reason, it.item.entity)) }
                    failed = failedItems.size
                    done = batch.done + missing.size
                    skipped = batch.skipped
                    val cancelled = batch.cancelled || pushCancel
                    val closed = withContext(Dispatchers.IO) { runtime.pcClient.uploadDone() }
                    _state.value =
                        _state.value.copy(
                            push = PcTask(false, done, total, batch.bytes, 0, skipped, failed, fatalMsg, batch.avgSpeed),
                            pushFailedItems = failedItems.toList(),
                            message =
                                when {
                                    cancelled -> context.getString(R.string.transfer_push_cancelled, done, total)
                                    !fatalMsg.isNullOrBlank() -> fatalMsg
                                    failed > 0 -> context.getString(R.string.transfer_push_failed, done, total, failed)
                                    skipped > 0 -> context.getString(R.string.transfer_push_skipped, done - skipped, skipped)
                                    !closed && done == total -> context.getString(R.string.transfer_push_done_all, total, FileUtils.formatFileSize(batch.bytes))
                                    else -> context.getString(R.string.transfer_push_done, done, total, FileUtils.formatFileSize(batch.bytes))
                                },
                        )
                }.invokeOnCompletion { runtime.markActivity(false) }
        }

        private fun refuseWhileBusy(snapshot: TransferUiState) {
            _state.value = snapshot.copy(message = context.getString(R.string.transfer_stop_before_close))
        }

        fun stopPush() {
            if (_state.value.push?.active == true) {
                pushCancel = true
                // 停止即断：只置标志要等当前块写完/30s 读超时才退出，abortActive 立即关掉阻塞中的连接
                runtime.pcClient.abortActive()
            }
        }

        /** 停止「从电脑取回」：当前文件写到一半就中断，已入库的文件保留 */
        fun stopImport() {
            if (_state.value.importing) {
                importCancel = true
                runtime.pcClient.abortActive()
            }
        }

        override fun onCleared() {
            // 离开页面也不能让阻塞中的传输连接挂着；abortActive 会关闭快速通道长连接与在途 HTTP 连接
            runtime.pcClient.abortActive()
            super.onCleared()
        }

        fun toggleFolder(key: String) {
            val cur = _state.value.selected
            _state.value = _state.value.copy(selected = if (key in cur) cur - key else cur + key)
        }

        /** 批量勾选/取消（「取回」页按「分类 + 本月」一次勾一批） */
        fun toggleFolders(keys: List<String>) {
            val cur = _state.value.selected
            val target = keys.toSet()
            _state.value = _state.value.copy(selected = if (target.all { it in cur }) cur - target else cur + target)
        }

        fun importSelected() {
            val cs = _state.value
            if (cs.importing) return
            if (cs.push?.active == true) return refuseWhileBusy(cs)
            val chosen = cs.folders.filter { it.key in cs.selected }
            if (chosen.isEmpty()) {
                _state.value = cs.copy(message = context.getString(R.string.transfer_no_folder))
                return
            }
            importCancel = false
            runtime.markActivity(true)
            viewModelScope
                .launch {
                    var done = 0
                    var failed = 0
                    // 分母固定：开始时算一次（PC 报的总数，缺省退回目录 count 之和）；动态抬高会让百分比回退（#159）
                    var totalFiles = chosen.sumOf { it.count }
                    var bytes = 0L
                    var speedWindowAt = System.currentTimeMillis()
                    var speedWindowBytes = 0L
                    var shownSpeed = 0L
                    // 平均速度只在真正开始接收字节后起算，不含遍历文件夹/查询清单的准备时间
                    var importAvgStartedAt = 0L
                    var importAvg = 0L
                    // 用 copy 而非整份替换（#158）：cs 快照是旧的，否则会覆盖轮询刚更新的 folders/pcOnline/task
                    _state.value =
                        _state.value.copy(importing = true, importCancelled = false, importDone = 0, importTotal = totalFiles, importBytes = 0, importSpeed = 0, importAvgSpeed = 0, importError = null, message = null)
                    for (folder in chosen) {
                        if (importCancel) break
                        val list = withContext(Dispatchers.IO) { runtime.pcClient.files(folder.category, folder.date) }
                        if (list.isEmpty()) continue
                        val knownInCabinet =
                            withContext(Dispatchers.IO) {
                                runCatching {
                                    repository
                                        .getNameSizesByCategory(folder.category)
                                        .mapTo(HashSet()) { it.name to it.size }
                                }.getOrDefault(HashSet())
                            }
                        for (item in list) {
                            if (importCancel) break
                            if (!knownInCabinet.add(item.name to item.size)) {
                                done++
                                _state.value = _state.value.copy(importDone = done)
                                continue
                            }
                            try {
                                withContext(Dispatchers.IO) {
                                    val base = bytes
                                    // 瞬时断连当场最多重试 1 次（复用同一 .part 分片续传），全局错误抛出由外层熔断
                                    var attempt = 0
                                    while (true) {
                                        try {
                                            saveOne(folder.category, folder.date, item.name, item.size, item.originUuid, { read -> bytes = base + read }, { importCancel })
                                            break
                                        } catch (e: Exception) {
                                            val kind = (e as? TransferUploadException)?.kind ?: TransferErrorPolicy.classify(e.message)
                                            if (importCancel || kind == TransferErrorKind.CANCELLED || TransferErrorPolicy.isFatalBatchError(kind) || attempt >= 1) throw e
                                            attempt++
                                            kotlinx.coroutines.delay(800L)
                                        }
                                    }
                                }
                                done++
                            } catch (e: Exception) {
                                done++
                                knownInCabinet.remove(item.name to item.size)
                                if (!importCancel) {
                                    failed++
                                    val kind = (e as? TransferUploadException)?.kind ?: TransferErrorPolicy.classify(e.message)
                                    if (TransferErrorPolicy.isFatalBatchError(kind)) {
                                        importCancel = false
                                        failed = 0
                                        _state.value = _state.value.copy(importError = e.message, message = e.message)
                                        break
                                    }
                                    _state.value = _state.value.copy(importError = e.message)
                                }
                            }
                            val now = System.currentTimeMillis()
                            if (now - speedWindowAt >= SPEED_WINDOW_MS) {
                                val elapsed = (now - speedWindowAt).coerceAtLeast(1L)
                                shownSpeed = ((bytes - speedWindowBytes) * 1000L / elapsed).coerceAtLeast(0L)
                                speedWindowAt = now
                                speedWindowBytes = bytes
                            }
                            if (importAvgStartedAt == 0L && bytes > 0L) importAvgStartedAt = System.currentTimeMillis()
                            if (importAvgStartedAt > 0L) {
                                val elapsedAvg = (System.currentTimeMillis() - importAvgStartedAt).coerceAtLeast(1L)
                                importAvg = (bytes * 1000L / elapsedAvg).coerceAtLeast(0L)
                            }
                            _state.value = _state.value.copy(importDone = done, importBytes = bytes, importSpeed = shownSpeed, importAvgSpeed = importAvg)
                        }
                    }
                    CabinetManager.triggerRefresh()
                    withContext(Dispatchers.IO) {
                        runCatching { identityStore.flush() }
                        runCatching { TransferIdentityStore.cleanupStaleDownloadParts(downloadPartsDir, TransferIdentityStore.STALE_PART_MAX_AGE_MS) }
                    }
                    val cancelled = importCancel
                    _state.value =
                        _state.value.copy(
                            importing = false,
                            importCancelled = cancelled,
                            // 保留真实分母：把它改成 done 会让进度条恒为 100%，
                            // 文案变成「已导入 535/535」，用户就看不出这一批本来该有多少个。
                            importError = if (failed > 0) context.getString(R.string.transfer_import_failed, failed) else null,
                            message =
                                if (cancelled) {
                                    context.getString(R.string.transfer_import_stopped, done - failed)
                                } else {
                                    context.getString(R.string.transfer_import_summary, done - failed, failed)
                                },
                        )
                }.invokeOnCompletion { runtime.markActivity(false) }
        }

        /**
         * 把电脑端的 yyyy-MM-dd 目录名解析成本地时区的入库时刻（当天 00:00）。
         *
         * 用 SimpleDateFormat 而非 java.time：minSdk 是 24，java.time 在 API 26 以下没有脱糖支持，会崩。
         * 解析失败（目录名异常）时返回 null，调用方退回「当前时间」。
         */
        private fun folderDateMillis(date: String): Long? =
            runCatching {
                val format = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
                format.isLenient = false
                format.parse(date)?.time
            }.getOrNull()

        private companion object {
            /** 令牌文件名（PC 端通过 adb 读取外部私有目录下的同名文件） */
            const val TOKEN_FILE_NAME = "pjm_transfer_token"

            /** 速率显示的时间窗：1 秒平均值，避免瞬时抖动 */
            const val SPEED_WINDOW_MS = 1000L
        }

        private suspend fun saveOne(
            category: String,
            date: String,
            name: String,
            expectedSize: Long,
            originUuid: String = "",
            onBytes: (Long) -> Unit,
            isCancelled: () -> Boolean,
        ) {
            val root = CabinetPaths.cabinetRoot(context)
            val dir = File(root, category).apply { mkdirs() }
            val ext = FileUtils.getFileExtension(name)
            val uuid = UUID.randomUUID().toString()
            // 断点续传分片放在隐藏子目录 .transfer-tmp/ 里（全量同步只扫分类顶层 isFile，不会误索引），
            // 命名由内容参数哈希决定：中途断网或重进页面再次取同一文件时复用已有分片继续下载，超过 7 天才清理。
            val part = TransferIdentityStore.partFileFor(downloadPartsDir, category, date, name, expectedSize)
            val final = File(dir, if (ext.isEmpty()) uuid else uuid + "." + ext)
            try {
                runtime.pcClient.download(category, date, name, part, onBytes, isCancelled, expectedSize)
            } catch (e: Exception) {
                // 保留未写完的分片供下次断点续传（在 .transfer-tmp 隔离目录，过期自动清理）
                throw e
            }
            // 先刷盘再改名：只写进页缓存就 rename，进程/设备在回写前掉电，目录里会出现一个
            // 名字正确、内容残缺（甚至 0 字节）的文件 —— 它长度非 0 检查能过，入库后就是坏档。
            // 必须 fsync 到存储介质后，rename 才真正表示「这份内容已经是完整的」。
            try {
                java.io.FileOutputStream(part, true).use { it.fd.sync() }
            } catch (e: Exception) {
                part.delete()
                throw e
            }
            val stamp = folderDateMillis(date) ?: System.currentTimeMillis()
            // 取回的是以前上传过的旧文件：把磁盘 mtime 也恢复为原文件日期，
            // 列表日期、文件图与热力图三处口径一致，之后再上传仍回到同一日期目录。
            part.setLastModified(stamp)
            val entity =
                FileEntity(
                    relativePath = category + "/" + final.name,
                    name = name,
                    size = part.length(),
                    category = category,
                    // 与 importedAt / importedDay 同源：重建索引不会把日期改回下载当天
                    lastModified = part.lastModified(),
                    isImage = FileUtils.isImageFile(name),
                    extension = ext,
                    contentHash = null,
                    importedAt = stamp,
                    // 取回的文件按电脑上的日期目录回填入库日，热力图才不会把老文件堆到今天
                    importedDay = FileEntity.importedDayOf(stamp, stamp),
                )
            // 崩溃安全的发布顺序：完整临时文件 → 原子改名到正式路径 → 写索引。
            // 先写库再改名会在两者之间留下「有行无文件」的幽灵条目，且临时文件会被清理。
            // 若改名后写库失败：先尝试删掉刚发布的正式文件；删除失败则保留正式文件，
            // 让下一次全量同步把它认领为正式资产，绝不把完整内容留在会被冷启动清理的临时名下。
            CabinetManager.withPublishLock {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    if (!part.renameTo(final)) {
                        part.delete()
                        error(context.getString(R.string.transfer_write_cabinet_failed))
                    }
                    try {
                        repository.upsert(entity)
                    } catch (e: Exception) {
                        runCatching { final.delete() }
                        throw e
                    }
                    runCatching {
                        identityStore.rememberImported(entity.relativePath, originUuid, category, name, entity.size, date)
                    }
                }
            }
            // 取回的文件没有内容指纹：跨设备查重与完整性抽查都要等下一次扫描才覆盖到这批文件（#162）。
            // 这里补算一次 MD5，异步进行、不阻塞导入进度。
            // 用定向 UPDATE 而非整行 upsert：算指纹期间用户可能已经删了这个文件，
            // upsert 会把刚删掉的行重新插回去，留下打不开的幽灵条目。
            val finalFile = final
            viewModelScope.launch(Dispatchers.IO) {
                runCatching {
                    val hash = CabinetManager.calculateHash(finalFile)
                    if (hash != null) {
                        repository.updateContentHash(entity.relativePath, hash)
                    }
                }.onFailure {
                    PjmLogger.w("TransferViewModel", "取回文件补算指纹失败: " + finalFile.name)
                }
            }
        }

        // 服务、令牌、轮询都归 [TransferServerRuntime]（应用级单例）。
        // 页面销毁不能停服务：否则 AI 从聊天页打开的服务，用户一离开设置页就被
        // 这里误杀；关闭只由用户/AI 的显式动作触发。
    }
