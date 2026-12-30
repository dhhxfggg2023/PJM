package com.dhhxfggg.pjm.ui.viewmodel

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.db.TransferFileRow
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.data.repository.FileRepository
import com.dhhxfggg.pjm.domain.transfer.PcFolder
import com.dhhxfggg.pjm.domain.transfer.PcLinkClient
import com.dhhxfggg.pjm.domain.transfer.PcTask
import com.dhhxfggg.pjm.domain.transfer.PushJobItem
import com.dhhxfggg.pjm.domain.transfer.PushResumeFilter
import com.dhhxfggg.pjm.domain.transfer.PushScopePolicy
import com.dhhxfggg.pjm.domain.transfer.PushSelectionSummary
import com.dhhxfggg.pjm.domain.transfer.TransferIdentityStore
import com.dhhxfggg.pjm.domain.transfer.TransferImportRunner
import com.dhhxfggg.pjm.domain.transfer.TransferPushPlanRunner
import com.dhhxfggg.pjm.domain.transfer.TransferServerRuntime
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.CabinetPaths
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.domain.util.FingerprintBackfill
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Date
import javax.inject.Inject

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
    val dates: List<String> = emptyList(),
    val dateCounts: Map<String, Int> = emptyMap(),
    val selectedDates: Set<String> = emptySet(),
    val pushDateMode: PushScopePolicy.DateMode = PushScopePolicy.DateMode.ALL,
    val selectedPushCategories: Set<String> = PushScopePolicy.ALL_CATEGORIES.toSet(),
    val categoryDayStats: Map<String, Map<String, Pair<Int, Long>>> = emptyMap(),
    val pushSummary: PushSelectionSummary? = null,
    val checking: Boolean = false,
    val task: PcTask? = null,
    val push: PcTask? = null,
    val pushFailedItems: List<TransferFailedItem> = emptyList(),
    val importing: Boolean = false,
    val importCancelled: Boolean = false,
    val importDone: Int = 0,
    val importTotal: Int = 0,
    val importBytes: Long = 0L,
    val importSpeed: Long = 0L,
    val importAvgSpeed: Long = 0L,
    val importError: String? = null,
    val message: String? = null,
)

/** 页面状态持有者：传输编排在 TransferImportRunner / TransferPushPlanRunner 中执行。 */
@HiltViewModel
class TransferViewModel
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val repository: FileRepository,
        private val runtime: TransferServerRuntime,
    ) : ViewModel() {
        @Volatile private var pushCancel = false

        @Volatile private var importCancel = false

        private val _state = MutableStateFlow(TransferUiState())
        val state: StateFlow<TransferUiState> = _state.asStateFlow()

        private val identityStore: TransferIdentityStore by lazy {
            TransferIdentityStore(File(context.filesDir, "pjm_transfer_ids.properties"))
        }
        private val downloadPartsDir: File by lazy { File(CabinetPaths.cabinetRoot(context), ".transfer-tmp") }

        init {
            viewModelScope.launch {
                runtime.state.collect { cur ->
                    val s = _state.value
                    val nextSel = s.selected.filterTo(mutableSetOf()) { key -> cur.folders.any { it.key == key } }
                    _state.value =
                        s.copy(
                            serverRunning = cur.running,
                            starting = cur.starting,
                            port = cur.port,
                            pcOnline = cur.pcOnline,
                            pcRoot = cur.pcRoot,
                            pcFs = cur.pcFs,
                            pcFree = cur.pcFree,
                            pcTotal = cur.pcTotal,
                            folders = cur.folders,
                            task = cur.task,
                            selected = if (nextSel.size != s.selected.size) nextSel else s.selected,
                        )
                }
            }
            refreshDates()
        }

        fun storageUsableBytes(): Long = context.filesDir.usableSpace.coerceAtLeast(0L)

        fun storageTotalBytes(): Long = context.filesDir.totalSpace.coerceAtLeast(0L)

        fun daySummaryForCategories(
            day: String,
            categories: Set<String>,
        ): Pair<Int, Long> {
            var count = 0
            var bytes = 0L
            for (c in categories) {
                val v = _state.value.categoryDayStats[c]?.get(day) ?: continue
                count += v.first
                bytes += v.second
            }
            return count to bytes
        }

        fun toggleServer() {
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

        fun probe() {
            if (_state.value.checking) return
            _state.value = _state.value.copy(checking = true, message = context.getString(R.string.transfer_checking_connection))
            viewModelScope.launch {
                val msg = runtime.probe()
                _state.value = _state.value.copy(checking = false, message = msg)
                toast(msg)
            }
        }

        fun refreshDates() {
            viewModelScope.launch {
                runtime.refreshFiles()
                val (list, stats) = withContext(Dispatchers.IO) { loadDateAndStats() }
                updateState {
                    it.copy(
                        dates = list,
                        dateCounts =
                            stats.values.fold(HashMap()) { acc, m ->
                                for ((d, v) in m) acc[d] = (acc[d] ?: 0) + v.first
                                acc
                            },
                        categoryDayStats = stats,
                        selectedDates = it.selectedDates.intersect(list.toSet()),
                    )
                }
            }
        }

        private suspend fun loadDateAndStats(): Pair<List<String>, Map<String, Map<String, Pair<Int, Long>>>> {
            val dao = runtime.transferQueryDaoOrNull()
            if (dao != null) {
                val daysRaw = runCatching { dao.allImportDays() }.getOrDefault(emptyList())
                val detail = runCatching { dao.summarizeAllDayCategoryPairs() }.getOrDefault(emptyList())
                val map = HashMap<String, MutableMap<String, Pair<Int, Long>>>()
                for (r in detail) map.getOrPut(r.category) { HashMap() }[formatEpochDay(r.epochDay.toLong())] = r.cnt to r.bytes
                return daysRaw.map { formatEpochDay(it.toLong()) } to map
            }
            val groups = runCatching { repository.getImportCountsByDay() }.getOrDefault(emptyList())
            val gm = groups.associate { formatEpochDay(it.epochDay.toLong()) to it.count }
            val map = HashMap<String, MutableMap<String, Pair<Int, Long>>>()
            for (c in PushScopePolicy.ALL_CATEGORIES) map[c] = gm.mapValues { it.value to 0L }.toMutableMap()
            return groups.map { formatEpochDay(it.epochDay.toLong()) }.sortedDescending() to map
        }

        private fun updateState(transform: (TransferUiState) -> TransferUiState) {
            val s = transform(_state.value)
            _state.value =
                s.copy(
                    pushSummary = PushScopePolicy.summarize(s.pushDateMode, s.selectedPushCategories, s.selectedDates, s.categoryDayStats, busy = s.push?.active == true || s.checking || s.importing),
                )
        }

        fun togglePushCategory(category: String) = updateState { it.copy(selectedPushCategories = PushScopePolicy.toggleCategory(it.selectedPushCategories, category)) }

        fun selectAllPushCategories() = updateState { it.copy(selectedPushCategories = PushScopePolicy.ALL_CATEGORIES.toSet()) }

        fun setPushDateMode(mode: PushScopePolicy.DateMode) = updateState { it.copy(pushDateMode = mode) }

        fun addRecentDays(n: Int) = updateState { it.copy(selectedDates = it.selectedDates + PushScopePolicy.recentDays(it.dates, n)) }

        fun toggleDate(day: String) =
            updateState {
                val cur = it.selectedDates
                it.copy(selectedDates = if (day in cur) cur - day else cur + day)
            }

        fun toggleDates(days: List<String>) = updateState { it.copy(selectedDates = PushScopePolicy.toggleGroup(it.selectedDates, days)) }

        fun clearDates() = updateState { it.copy(selectedDates = emptySet()) }

        fun toggleFolder(key: String) {
            val cur = _state.value.selected
            _state.value = _state.value.copy(selected = if (key in cur) cur - key else cur + key)
        }

        fun toggleFolders(keys: List<String>) {
            val cur = _state.value.selected
            val target = keys.toSet()
            _state.value = _state.value.copy(selected = if (target.all { it in cur }) cur - target else cur + target)
        }

        fun startPush(dates: List<String>) {
            updateState { it.copy(pushDateMode = if (dates.isEmpty()) PushScopePolicy.DateMode.ALL else PushScopePolicy.DateMode.SELECTED, selectedDates = dates.toSet()) }
            startPushCurrent()
        }

        fun startPushCurrent() {
            val snapshot = _state.value
            if (snapshot.checking || snapshot.push?.active == true || snapshot.importing) return
            val categories = PushScopePolicy.normalizeCategories(snapshot.selectedPushCategories)
            if (!PushScopePolicy.canStart(snapshot.pushDateMode, categories.toSet(), snapshot.selectedDates, busy = false)) return
            val dates = PushScopePolicy.effectiveDates(snapshot.pushDateMode, snapshot.selectedDates)

            _state.value = snapshot.copy(checking = true, message = context.getString(R.string.transfer_checking_pc))
            runtime.markActivity(true)
            viewModelScope
                .launch {
                    val probe = withContext(Dispatchers.IO) { runtime.pcClient.state() }
                    if (probe == null || !probe.writable) {
                        val msg = if (probe == null) context.getString(R.string.transfer_pc_unreachable) else context.getString(R.string.transfer_pc_not_writable, probe.root)
                        updateState { it.copy(checking = false, pcOnline = probe != null, push = null, message = msg) }
                        runtime.markActivity(false)
                        return@launch
                    }
                    pushCancel = false
                    val fmt = PcLinkClient.DATE_FORMAT
                    val root = CabinetPaths.cabinetRoot(context)
                    val dao = runtime.transferQueryDaoOrNull()
                    val epochDays = dates.map { PushScopePolicy.epochDayOfLocalDate(it) }
                    _state.value =
                        _state.value.copy(
                            checking = false,
                            pcOnline = true,
                            message = null,
                            push = PcTask(active = true, done = 0, total = 0, bytes = 0, speed = 0, skipped = 0, failed = 0, error = null),
                            pushFailedItems = emptyList(),
                        )
                    var avgSpeedShown = 0L
                    val res =
                        TransferPushPlanRunner.run(
                            pageSize = 1000,
                            isCancelled = { pushCancel },
                            loadPage = { afterId, limit ->
                                withContext(Dispatchers.IO) {
                                    val rows: List<TransferFileRow> =
                                        if (dao != null) {
                                            when {
                                                epochDays.isEmpty() -> dao.pageLightBySelectedCategories(categories, afterId, limit)
                                                epochDays.size <= 900 -> dao.pageLightBySelectedCategoriesAndDays(categories, epochDays, afterId, limit)
                                                else -> {
                                                    // 超过 900 个日期：合并相邻日期为区间查询，绝不拼超过 SQLite 999 参数的 IN
                                                    val sorted = epochDays.sorted()
                                                    val ranges = ArrayList<Pair<Int, Int>>()
                                                    var fromD = sorted.first()
                                                    var prevD = fromD
                                                    for (d in sorted.drop(1)) {
                                                        if (d - prevD > 1) {
                                                            ranges.add(fromD to prevD)
                                                            fromD = d
                                                        }
                                                        prevD = d
                                                    }
                                                    ranges.add(fromD to prevD)
                                                    val outRows = ArrayList<TransferFileRow>()
                                                    for ((f, t) in ranges) outRows.addAll(dao.pageLightBySelectedCategoriesAndRange(categories, f, t, afterId, limit))
                                                    outRows.filter { r -> r.id > afterId }.sortedBy { it.id }.take(limit)
                                                }
                                            }
                                        } else {
                                            emptyList()
                                        }
                                    rows.map { r ->
                                        val e = r.toFileEntity()
                                        val stamp = e.importedAt.takeIf { it > 0 } ?: e.lastModified
                                        PushJobItem(e, File(root, e.relativePath), fmt.format(Date(stamp)), FileUtils.normalizedDisplayName(e), TransferIdentityStore.uuidForUpload(e.relativePath, identityStore))
                                    }
                                }
                            },
                            filterAlreadyPushed = { batch ->
                                withContext(Dispatchers.IO) {
                                    val out = HashSet<String>()
                                    val itemsForCat = batch.groupBy { it.entity.category }
                                    var okAll = true
                                    for ((cat, group) in itemsForCat) {
                                        val set = group.mapTo(HashSet()) { cat + "|" + it.uuid }
                                        val hits = runCatching { runtime.pcClient.openGet(PushResumeFilter.scopeQuery(cat, "")).use { r -> PushResumeFilter.intersectStream(r, set) } }.getOrNull()
                                        if (hits == null) {
                                            okAll = false
                                            break
                                        }
                                        for (item in group) if (cat + "|" + item.uuid in hits) out.add(item.uuid)
                                    }
                                    if (okAll) out else emptySet()
                                }
                            },
                            transferOne = { item, index, count, onSent ->
                                withContext(Dispatchers.IO) {
                                    runtime.pcClient.upload(item.entity.category, item.day, item.name, item.uuid, item.file, index, count, { pushCancel }, onSent)
                                }
                            },
                            onProgress = { d, t, b, sk, f, sp, avg, err ->
                                if (avg > 0L) avgSpeedShown = avg
                                _state.value = _state.value.copy(push = PcTask(true, d, t, b, sp, sk, f, err, avg))
                            },
                        )
                    withContext(Dispatchers.IO) { runCatching { runtime.pcClient.uploadDone() } }
                    val failedItems = res.failedItems.map { TransferFailedItem(it.item.name, it.reason, it.item.entity) }
                    val skipped = res.alreadyOnPc
                    val done = res.processedCount
                    val total = done
                    updateState {
                        it.copy(
                            push = PcTask(false, done, total, res.bytes, 0, skipped, failedItems.size, res.fatalError, avgSpeedShown),
                            pushFailedItems = failedItems,
                            message =
                                when {
                                    res.cancelled -> context.getString(R.string.transfer_push_cancelled, done, total)
                                    !res.fatalError.isNullOrBlank() -> res.fatalError
                                    failedItems.isNotEmpty() -> context.getString(R.string.transfer_push_failed, done, total, failedItems.size)
                                    skipped > 0 -> context.getString(R.string.transfer_push_skipped, res.pushedCount, skipped)
                                    else -> context.getString(R.string.transfer_push_done_all, res.pushedCount, FileUtils.formatFileSize(res.bytes))
                                },
                        )
                    }
                }.invokeOnCompletion { runtime.markActivity(false) }
        }

        internal fun pcClientForDryRun() = runtime.pcClient

        internal fun transferDaoForDryRun() = runtime.transferQueryDaoOrNull()

        internal fun identityStoreForDryRun() = identityStore

        internal fun showMessage(msg: String) = updateState { it.copy(message = msg) }

        internal fun dryRunScope() = viewModelScope

        fun stopPush() {
            if (_state.value.push?.active == true) {
                pushCancel = true
                runtime.pcClient.abortActive()
            }
        }

        fun stopImport() {
            if (_state.value.importing) {
                importCancel = true
                runtime.pcClient.abortActive()
            }
        }

        override fun onCleared() {
            runtime.pcClient.abortActive()
            super.onCleared()
        }

        fun importSelected() {
            val cs = _state.value
            if (cs.importing) return
            if (cs.push?.active == true) {
                _state.value = cs.copy(message = context.getString(R.string.transfer_stop_before_close))
                return
            }
            val chosen = cs.folders.filter { it.key in cs.selected }
            if (chosen.isEmpty()) {
                _state.value = cs.copy(message = context.getString(R.string.transfer_no_folder))
                return
            }
            importCancel = false
            runtime.markActivity(true)
            viewModelScope
                .launch {
                    val root = CabinetPaths.cabinetRoot(context)
                    downloadPartsDir.mkdirs()
                    _state.value =
                        cs.copy(
                            importing = true,
                            importCancelled = false,
                            importDone = 0,
                            importTotal = chosen.sumOf { it.count },
                            importBytes = 0,
                            importSpeed = 0,
                            importAvgSpeed = 0,
                            importError = null,
                            message = null,
                        )
                    val knownCache = HashMap<String, Set<Pair<String, Long>>>()
                    val r =
                        TransferImportRunner.run(
                            cabinetRoot = root,
                            partsDir = downloadPartsDir,
                            identityStore = identityStore,
                            chosen = chosen,
                            isCancelled = { importCancel },
                            listFiles = { cat, day -> withContext(Dispatchers.IO) { runtime.pcClient.files(cat, day) } },
                            loadKnown = { cat ->
                                val hit = knownCache[cat]
                                if (hit != null) {
                                    hit
                                } else {
                                    withContext(Dispatchers.IO) {
                                        runCatching { repository.getNameSizesByCategory(cat).mapTo(HashSet()) { ns -> ns.name to ns.size } }.getOrDefault(emptySet())
                                    }.also { knownCache[cat] = it }
                                }
                            },
                            usableBytesExact = { context.filesDir.usableSpace },
                            totalCapacity = { context.filesDir.totalSpace },
                            downloadToPart = { cat, day, name, target, expectedSize, onBytes, isCancelled ->
                                withContext(Dispatchers.IO) { runtime.pcClient.download(cat, day, name, target, onBytes, isCancelled, expectedSize) }
                            },
                            renameAndInsert = { part, finalFile, entity ->
                                withContext(NonCancellable) {
                                    CabinetManager.withPublishLock {
                                        if (!part.renameTo(finalFile)) error(context.getString(R.string.transfer_write_cabinet_failed))
                                        try {
                                            repository.upsert(entity)
                                        } catch (e: Exception) {
                                            runCatching { finalFile.delete() }
                                            throw e
                                        }
                                    }
                                }
                            },
                            onHashBackfill = { FingerprintBackfill.start(context, runtime.fileDao) },
                            onProgress = { d, total, bytes, _, f, sp, avg ->
                                _state.value =
                                    _state.value.copy(
                                        importDone = d,
                                        importTotal = total,
                                        importBytes = bytes,
                                        importSpeed = sp,
                                        importAvgSpeed = avg,
                                        importError = if (f > 0) context.getString(R.string.transfer_import_failed, f) else null,
                                    )
                            },
                        )
                    CabinetManager.triggerRefresh()
                    withContext(Dispatchers.IO) {
                        runCatching { TransferIdentityStore.cleanupStaleDownloadParts(downloadPartsDir, TransferIdentityStore.STALE_PART_MAX_AGE_MS) }
                    }
                    val msg =
                        when {
                            !r.fatalError.isNullOrBlank() -> r.fatalError
                            r.cancelled -> context.getString(R.string.transfer_import_stopped, r.importedCount)
                            else -> context.getString(R.string.transfer_import_summary, r.importedCount, r.failedCount)
                        }
                    _state.value =
                        _state.value.copy(
                            importing = false,
                            importCancelled = r.cancelled,
                            importError = if (r.failedCount > 0) context.getString(R.string.transfer_import_failed, r.failedCount) else null,
                            message = msg,
                        )
                    toast(msg)
                }.invokeOnCompletion { runtime.markActivity(false) }
        }

        private fun toast(text: String) {
            if (text.isNotBlank()) AppNoticeBus.info(title = text)
        }
    }
