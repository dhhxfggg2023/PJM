package com.dhhxfggg.pjm.ui.viewmodel

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.db.FileDao
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.transfer.CabinetTransferServer
import com.dhhxfggg.pjm.domain.transfer.PcFolder
import com.dhhxfggg.pjm.domain.transfer.PcLinkClient
import com.dhhxfggg.pjm.domain.transfer.PcTask
import com.dhhxfggg.pjm.domain.util.AppNoticeBus
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.CabinetPaths
import com.dhhxfggg.pjm.domain.util.CryptoUtils
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.domain.util.upsertLocked
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.isActive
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
// debounce 是 @FlowPreview：这里用它把「逐个文件删除」的一百个刷新信号合并成一次重读，
// 语义稳定（读到的必然是最终状态），因此显式接受这个 preview API。
@OptIn(FlowPreview::class)
class TransferViewModel
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val fileDao: FileDao,
    ) : ViewModel() {
        // 服务线程会并发读取；整体替换为不可变 List，标记 volatile 保证可见性
        @Volatile
        private var files: List<FileEntity> = emptyList()

        // 与电脑端共享同一个令牌：手机端写文件，PC 经 adb 读取后校验；
        // 每次开服务都会换令牌，关闭后清空，旧令牌立即失效。
        private val client = PcLinkClient(authTokenProvider = { transferToken })
        private var pollJob: Job? = null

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

        // 传输令牌：每次开启服务随机生成，写入外部私有目录供 PC 经 adb 读取。
        // 不写应用私有目录（shell 进程读不到），也绝不硬编码。
        @Volatile
        private var transferToken: String? = null

        private val server =
            CabinetTransferServer(
                cabinetRoot = CabinetPaths.cabinetRoot(context),
                filesProvider = { files },
                displayName = { FileUtils.normalizedDisplayName(it) },
                authTokenProvider = { transferToken },
            )

        private val _state = MutableStateFlow(TransferUiState())
        val state: StateFlow<TransferUiState> = _state.asStateFlow()

        init {
            // 库一变就重新读清单：服务起来之后新入库/删除的文件，电脑端必须立刻能看到。
            // 只在开启服务与手动点刷新时读一次清单的话，PC 端拿到的永远是启动那一刻的快照。
            //
            // debounce(300)：删文件是**逐个**发信号的（一次删 100 个就是 100 个信号），
            // 不合并就是 100 次全库重读。合并成一次，读到的自然是最终状态。
            viewModelScope.launch {
                CabinetManager.refreshSignal.debounce(300).collect {
                    reloadFileList()
                }
            }
        }

        /**
         * 重新读一遍库内清单并同步给传输服务。
         *
         * 清单换成新的 List 实例后，服务端的路径索引也会随之重建（见
         * [CabinetTransferServer.refreshIndex]），于是 /file 请求不再全表扫。
         */
        private suspend fun reloadFileList() {
            val fresh = withContext(Dispatchers.IO) { loadAllFiles() }
            files = fresh
            server.refreshIndex()
        }

        fun toggleServer() {
            if (_state.value.serverRunning) {
                // 正在推送或取回时不能关服务：关掉会把 importing、importDone、importTotal 一起清零，
                // 进度条与「停止」按钮随之消失，但协程仍在 viewModelScope 上运行、已打开的下载流
                // 也会把当前文件传完 —— 用户既看不到进度也点不到停止。应先「停止」结束本批再关服务。
                if (_state.value.push?.active == true || _state.value.importing) {
                    toast(context.getString(R.string.transfer_stop_before_close))
                    return
                }
                pollJob?.cancel()
                server.stop()
                transferToken = null
                deleteTransferToken()
                _state.value = TransferUiState()
                return
            }
            _state.value = _state.value.copy(starting = true, message = null)
            viewModelScope.launch {
                reloadFileList()
                // 先落令牌再启动服务：PC 连上后先读令牌，再发第一个数据请求
                val token =
                    java.util.UUID
                        .randomUUID()
                        .toString()
                        .replace("-", "")
                transferToken = token
                writeTransferToken(token)
                val ok = withContext(Dispatchers.IO) { server.start() }
                if (!ok) {
                    // 启动失败必须回收令牌（#156）：
                    // 令牌文件与内存里的 transferToken 都还留着，
                    // 而外部私有目录里的令牌文件在 Android 10 及以下可被其它应用读取。
                    deleteTransferToken()
                    transferToken = null
                    // 状态用 copy 而不是整个重建：整个重置会把 starting 之外的历史字段一起丢
                    // 失败原因用服务端记下的真实异常：原来固定写「端口被占用」，
                    // 而绑定失败还可能是权限不足等其它原因，用户照着固定文案永远查不出症结。
                    val reason = server.lastStartError
                    _state.value =
                        _state.value.copy(
                            serverRunning = false,
                            starting = false,
                            message =
                                if (reason.isNullOrBlank()) {
                                    context.getString(R.string.transfer_start_port_busy)
                                } else {
                                    reason
                                },
                        )
                    return@launch
                }
                _state.value =
                    _state.value.copy(serverRunning = true, starting = false, port = server.port, message = null)
                startPolling()
                refreshDates()
            }
        }

        private fun startPolling() {
            pollJob?.cancel()
            pollJob =
                viewModelScope.launch {
                    while (isActive) {
                        // 电脑端 PJM-Link 是单线程：手机正在推文件时，state() 请求会在对端排队，
                        // 超过 8s 读超时后返回 null，被误判成「电脑端离线」。
                        // 推送期间进度完全由手机本地计算，无需电脑端回报，因此这几轮直接跳过，
                        // 推完（push.active 变为 false）立刻恢复轮询。
                        if (_state.value.push?.active == true) {
                            delay(1200)
                            continue
                        }
                        val snapshot = withContext(Dispatchers.IO) { client.state() }
                        val cur = _state.value
                        _state.value =
                            if (snapshot == null) {
                                cur.copy(pcOnline = false, task = null)
                            } else {
                                cur.copy(
                                    pcOnline = true,
                                    pcRoot = snapshot.root,
                                    pcFs = snapshot.fs,
                                    pcFree = snapshot.free,
                                    pcTotal = snapshot.total,
                                    // folders 只在**内容真的变了**时才换新实例（#160）：
                                    // 轮询每 1.2s 一次，每次都整体替换成新 List 的话，
                                    // 下游任何 remember(folders) 都会每秒失效重建。
                                    folders =
                                        if (cur.folders == snapshot.folders) {
                                            cur.folders
                                        } else {
                                            snapshot.folders
                                        },
                                    task = snapshot.task,
                                    // selected 只在真的有变化时才换新实例：
                                    // 每轮都 filter 一遍再 toSet() 的话，即使结果没变也是新对象，
                                    selected =
                                        if (cur.selected.isEmpty()) {
                                            cur.selected
                                        } else {
                                            val valid = cur.selected.filter { key -> snapshot.folders.any { it.key == key } }.toSet()
                                            if (valid == cur.selected) cur.selected else valid
                                        },
                                )
                            }
                        delay(1200)
                    }
                }
        }

        private fun tokenFile(): File? = context.getExternalFilesDir(null)?.let { File(it, TOKEN_FILE_NAME) }

        /** 原子写令牌文件：PC 可能在服务启动瞬间读取，避免读到半截内容 */
        private fun writeTransferToken(token: String) {
            runCatching {
                val dir = context.getExternalFilesDir(null) ?: return
                if (!dir.exists()) dir.mkdirs()
                val target = File(dir, TOKEN_FILE_NAME)
                val tmp = File(dir, "$TOKEN_FILE_NAME.tmp")
                tmp.writeText(token)
                if (!tmp.renameTo(target)) {
                    target.writeText(token)
                    tmp.delete()
                }
            }.onFailure { PjmLogger.w("Transfer", context.getString(R.string.transfer_token_write_failed), it) }
        }

        private fun deleteTransferToken() {
            runCatching { tokenFile()?.delete() }
        }

        /** 重新读一遍库内清单：服务启动后新入库/删除的文件，PC 端与网页必须能看到 */
        private suspend fun loadAllFiles(): List<FileEntity> =
            CabinetManager.CATEGORIES.flatMap { category ->
                runCatching { fileDao.getFilesByCategoryOnce(category) }.getOrDefault(emptyList())
            }

        /** 重新读一遍可选日期（入库后日期会变多，回页面时刷新） */
        fun refreshDates() {
            viewModelScope.launch {
                // 日期与文件清单必须一起刷新，只刷日期会让服务开启后新建的文件在 PC 端永远看不到
                reloadFileList()
                val groups = withContext(Dispatchers.IO) { runCatching { fileDao.getImportCountsByDay() }.getOrDefault(emptyList()) }
                // 日期列表走 importedDay 索引的 DISTINCT + DESC + LIMIT，不必为列名把全表分组结果排序；
                // 数量仍取自 groups（没有按日期求数量的 DAO 方法能替掉这次聚合）。
                // 聚合结果给的是整数入库日；电脑端目录名要 yyyy-MM-dd，在这里统一转换，
                // 免得 SQL 为了拼字符串再对每行求一次 date(...)，把索引让给热力图用
                val recentDays =
                    withContext(Dispatchers.IO) {
                        // 限制 40 天：跨年库全量去重会让按月分组的日期网格膨胀、刷新变慢。
                        runCatching { fileDao.getRecentImportDays(40) }.getOrDefault(emptyList())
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
            if (text.isBlank()) return
            // 走应用内自绘提示条：系统 Toast 的字体与圆角不受主题控制，
            // 在这套玻璃拟态界面里是唯一不符合风格的控件。
            AppNoticeBus.info(title = text)
        }

        /** 手动测试与电脑端的连通性（「测试连接」按钮） */
        fun probe() {
            // 先同步置门禁再 launch，避免连点时在协程置位前重复发起探测。
            if (_state.value.checking) return
            _state.value = _state.value.copy(checking = true, message = context.getString(R.string.transfer_checking_connection))
            viewModelScope.launch {
                _state.value = _state.value.copy(checking = true, message = context.getString(R.string.transfer_checking_connection))
                val snapshot = withContext(Dispatchers.IO) { client.state() }
                if (snapshot == null) {
                    _state.value =
                        _state.value.copy(
                            checking = false,
                            pcOnline = false,
                            message = context.getString(R.string.transfer_connect_fail),
                        )
                    toast(_state.value.message ?: "")
                } else {
                    _state.value =
                        _state.value.copy(
                            checking = false,
                            pcOnline = true,
                            pcRoot = snapshot.root,
                            pcFs = snapshot.fs,
                            pcFree = snapshot.free,
                            pcTotal = snapshot.total,
                            folders = snapshot.folders,
                            message = context.getString(R.string.transfer_check_ok, context.getString(if (snapshot.writable) R.string.transfer_writable else R.string.transfer_readonly), FileUtils.formatFileSize(snapshot.free)),
                        )
                }
                toast(_state.value.message ?: "")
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
            // 先同步置门禁再 launch：否则慢网连点时两次调用都在协程里才置 checking，
            // 窗口期内会启动两个推送协程，同一批文件被上传两遍。
            _state.value = snapshot.copy(checking = true, message = context.getString(R.string.transfer_checking_pc))
            viewModelScope.launch {
                _state.value = _state.value.copy(checking = true, message = context.getString(R.string.transfer_checking_pc))
                val probe = withContext(Dispatchers.IO) { client.state() }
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
                            runCatching { fileDao.getFilesByCategoryOnce(category) }.getOrDefault(emptyList())
                        }
                    }
                // 数万条实体逐条格式化日期必须放在 IO：留在主线程会明显掉帧甚至 ANR
                val chosen =
                    withContext(Dispatchers.IO) {
                        all.filter { entity ->
                            val stamp = entity.importedAt.takeIf { it > 0 } ?: entity.lastModified
                            dates.isEmpty() || dates.contains(fmt.format(java.util.Date(stamp)))
                        }
                    }
                // 存在性与大小校验依赖磁盘 stat，同样在 IO 里一次性算好
                val existsOnDisk =
                    withContext(Dispatchers.IO) {
                        chosen.associateWith { entity ->
                            val file = File(CabinetPaths.cabinetRoot(context), entity.relativePath)
                            file.exists() && file.isFile && file.length() == entity.size
                        }
                    }
                if (chosen.isEmpty()) {
                    _state.value = _state.value.copy(checking = false, pcOnline = true, push = null, message = context.getString(R.string.transfer_no_files))
                    return@launch
                }
                val planBytes = chosen.sumOf { it.size }
                val total = chosen.size
                var done = 0
                var failed = 0
                var skipped = 0
                var bytes = 0L
                val failedItems = mutableListOf<TransferFailedItem>()
                var lastUiAt = 0L
                // 速率用 1 秒时间窗的平均值：150ms 的瞬时差值跳得太快，肉眼读不出来
                var speedWindowAt = System.currentTimeMillis()
                var speedWindowBytes = 0L
                var shownSpeed = 0L
                // 总平均速度：只统计真正传输的部分 —— 从第一个实际传出的字节开始计时，
                // 跳过的文件既不进分子也不进分母（否则"上次已传"的体量会摊进平均速度）。
                var avgStartedAt = 0L
                var avgSpeed = 0L
                pushCancel = false
                _state.value =
                    _state.value.copy(
                        checking = false,
                        pcOnline = true,
                        message = context.getString(R.string.transfer_preparing, total, FileUtils.formatFileSize(planBytes)),
                        push = PcTask(active = true, done = 0, total = total, bytes = 0, speed = 0, skipped = 0, failed = 0, error = null),
                        pushFailedItems = emptyList(),
                    )
                for (entity in chosen) {
                    if (pushCancel) break
                    val stamp = entity.importedAt.takeIf { it > 0 } ?: entity.lastModified
                    val day = fmt.format(java.util.Date(stamp))
                    val name = FileUtils.normalizedDisplayName(entity)
                    // 身份以库里文件的 uuid 为准：改名、改入库时间都不影响「是不是同一个文件」
                    val uuid = entity.relativePath.substringAfterLast('/').substringBeforeLast('.')
                    val base = bytes
                    val file = File(CabinetPaths.cabinetRoot(context), entity.relativePath)
                    if (existsOnDisk[entity] != true) {
                        failed++
                        done++
                        failedItems.add(
                            TransferFailedItem(name, context.getString(R.string.transfer_file_mismatch, name), entity),
                        )
                        _state.value =
                            _state.value.copy(
                                push = PcTask(true, done, total, bytes, 0, skipped, failed, context.getString(R.string.transfer_file_mismatch, name)),
                            )
                        continue
                    }
                    try {
                        val skippedOnPc =
                            withContext(Dispatchers.IO) {
                                client.upload(entity.category, day, name, uuid, file, done + 1, total, { pushCancel }) { sent ->
                                    bytes = base + sent
                                    val now = System.currentTimeMillis()
                                    if (now - lastUiAt >= 150) {
                                        lastUiAt = now
                                        if (now - speedWindowAt >= SPEED_WINDOW_MS) {
                                            val elapsed = (now - speedWindowAt).coerceAtLeast(1L)
                                            shownSpeed = ((bytes - speedWindowBytes) * 1000L / elapsed).coerceAtLeast(0L)
                                            speedWindowAt = now
                                            speedWindowBytes = bytes
                                        }
                                        if (avgStartedAt == 0L) avgStartedAt = now
                                        val elapsedAvg = (now - avgStartedAt).coerceAtLeast(1L)
                                        avgSpeed = (bytes * 1000L / elapsedAvg).coerceAtLeast(0L)
                                        _state.value =
                                            _state.value.copy(
                                                push = PcTask(true, done, total, bytes, shownSpeed, skipped, failed, null, avgSpeed),
                                            )
                                    }
                                }
                            }
                        // 电脑端说「这个我这儿已经有了」：跳过是它判的，本地只记账
                        if (skippedOnPc) skipped++
                        done++
                    } catch (e: Exception) {
                        if (pushCancel) break
                        failed++
                        done++
                        failedItems.add(TransferFailedItem(name, e.message.orEmpty(), entity))
                        _state.value =
                            _state.value.copy(
                                push = PcTask(true, done, total, bytes, 0, skipped, failed, e.message),
                            )
                    }
                    val now = System.currentTimeMillis()
                    if (now - speedWindowAt >= SPEED_WINDOW_MS) {
                        val elapsed = (now - speedWindowAt).coerceAtLeast(1L)
                        shownSpeed = ((bytes - speedWindowBytes) * 1000L / elapsed).coerceAtLeast(0L)
                        speedWindowAt = now
                        speedWindowBytes = bytes
                    }
                    lastUiAt = now
                    if (avgStartedAt == 0L && bytes > 0L) avgStartedAt = now
                    if (avgStartedAt > 0L) {
                        val elapsedAvg = (now - avgStartedAt).coerceAtLeast(1L)
                        avgSpeed = (bytes * 1000L / elapsedAvg).coerceAtLeast(0L)
                    }
                    _state.value =
                        _state.value.copy(
                            push = PcTask(true, done, total, bytes, shownSpeed, skipped, failed, _state.value.push?.error, avgSpeed),
                        )
                }
                val cancelled = pushCancel
                val closed = withContext(Dispatchers.IO) { client.uploadDone() }
                _state.value =
                    _state.value.copy(
                        push = PcTask(false, done, total, bytes, 0, skipped, failed, null, avgSpeed),
                        pushFailedItems = failedItems.toList(),
                        message =
                            when {
                                cancelled -> context.getString(R.string.transfer_push_cancelled, done, total)
                                failed > 0 -> context.getString(R.string.transfer_push_failed, done, total, failed)
                                skipped > 0 -> context.getString(R.string.transfer_push_skipped, done - skipped, skipped)
                                !closed && done == total -> context.getString(R.string.transfer_push_done_all, total, FileUtils.formatFileSize(bytes))
                                else -> context.getString(R.string.transfer_push_done, done, total, FileUtils.formatFileSize(bytes))
                            },
                    )
            }
        }

        fun stopPush() {
            if (_state.value.push?.active != true) return
            pushCancel = true
        }

        /** 停止「从电脑取回」：当前文件写到一半就中断，已入库的文件保留 */
        fun stopImport() {
            if (!_state.value.importing) return
            importCancel = true
        }

        fun toggleFolder(key: String) {
            val cur = _state.value.selected
            _state.value = _state.value.copy(selected = if (key in cur) cur - key else cur + key)
        }

        /** 批量勾选/取消（「取回」页按「分类 + 本月」一次勾一批） */
        fun toggleFolders(keys: List<String>) {
            if (keys.isEmpty()) return
            val cur = _state.value.selected
            val target = keys.toSet()
            val next = if (target.all { it in cur }) cur - target else cur + target
            _state.value = _state.value.copy(selected = next)
        }

        fun importSelected() {
            val cs = _state.value
            if (cs.importing) return
            val chosen = cs.folders.filter { it.key in cs.selected }
            if (chosen.isEmpty()) {
                _state.value = cs.copy(message = context.getString(R.string.transfer_no_folder))
                return
            }
            importCancel = false
            viewModelScope.launch {
                var done = 0
                var failed = 0
                // 分母固定：开始导入时算一次，之后不再变（#159）。
                // 动态抬高会让百分比中途回退；用 PC 端报的总数字段，
                // 缺失时才退回目录 count 之和。
                var totalFiles = chosen.sumOf { it.count }
                var bytes = 0L
                var speedWindowAt = System.currentTimeMillis()
                var speedWindowBytes = 0L
                var shownSpeed = 0L
                // 平均速度只在真正开始接收字节后起算，不含遍历文件夹/查询清单的准备时间
                var importAvgStartedAt = 0L
                var importAvg = 0L
                // 状态回写用 copy 而不是整份替换（#158）：
                // 协程启动前抓的 cs 快照是旧的，轮询线程在这 1.2s 里刚更新的
                // folders / pcOnline / task 会被旧值覆盖一帧。
                _state.value =
                    _state.value.copy(importing = true, importCancelled = false, importDone = 0, importTotal = totalFiles, importBytes = 0, importSpeed = 0, importAvgSpeed = 0, importError = null, message = null)
                for (folder in chosen) {
                    if (importCancel) break
                    val list = withContext(Dispatchers.IO) { client.files(folder.category, folder.date) }
                    if (list.isEmpty()) continue
                    // 分母**不**在这里动态抬高（#159）：
                    // coerceAtLeast(done + list.size) 会让进度分母在导入过程中变大，
                    // 百分比中途回退（用户看到进度条倒退）；
                    // 而空目录 continue 后它的 count 仍留在初始分母里，分母又会偏大。
                    // 所以「开始时算一次、只增不减」：见下面的 totalFiles 声明。
                    // 判断「这个文件已经在库里」以数据库为准：同一分类 + 同名 + 同大小。
                    // 用一份只增不减的 SharedPreferences 账本（且 key 里带电脑端日期目录）时，
                    // 删除文件不会清理、也认不出同一天换过的目录，从电脑取回、手机上删掉后再取回
                    // 就会被静默跳过；数据库行跟着文件一起删，天然没有这个问题。
                    //
                    // 每个分类只查一次库并建成本地集合：图片分类有数万条，若每个文件都单独查一次
                    // 「库里有没有」，整体是 O(文件数 × 库内条数)，取回会卡死。
                    // 集合在导入过程中同步 add，同一次取回里重复出现的文件也不会下两次。
                    val knownInCabinet =
                        withContext(Dispatchers.IO) {
                            runCatching {
                                fileDao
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
                                // saveOne 的 onBytes 回传的是【本文件累计读取字节】（见 PcLinkClient.download），
                                // 不能直接 += 到全局 bytes，否则一个 N 块文件会被记成 1+2+...+N 块。
                                // 与上传路径一致：先记 base，再用 base + 当前文件进度覆盖。
                                val base = bytes
                                saveOne(folder.category, folder.date, item.name, item.size, { read -> bytes = base + read }, { importCancel })
                            }
                            done++
                        } catch (e: Exception) {
                            done++
                            // 下载失败要把刚占位的键撤回来：否则同一次导入里后续出现的同名同大小文件
                            // 会被误判成「已在库」而跳过，而这批文件其实一个都没落盘。
                            knownInCabinet.remove(item.name to item.size)
                            // 用户主动停止不算失败：不弹红字，只在结尾给一句「已停止」
                            if (!importCancel) {
                                failed++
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
            }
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
            onBytes: (Long) -> Unit,
            isCancelled: () -> Boolean,
        ) {
            val root = CabinetPaths.cabinetRoot(context)
            val dir = File(root, category).apply { mkdirs() }
            val ext = FileUtils.getFileExtension(name)
            val uuid = UUID.randomUUID().toString()
            // 临时名必须带 CryptoUtils.TEMP_FILE_MARKER：下载中途被杀时残留的文件会留在分类目录里，
            // 而全量同步/命名迁移只靠 CabinetManager.isTransientFile（判本标记）过滤，
            // 用 ".part" 这种自定义后缀等于把半截文件直接暴露成正式资产。
            val part = File(dir, uuid + CryptoUtils.TEMP_FILE_MARKER + System.currentTimeMillis())
            val final = File(dir, if (ext.isEmpty()) uuid else uuid + "." + ext)
            try {
                // 把电脑端清单里报的大小一并传下去：电脑端若不回 Content-Length，
                // 完整性校验就靠这个值判断文件有没有被截断（见 PcLinkClient.download）。
                client.download(category, date, name, part, onBytes, isCancelled, expectedSize)
            } catch (e: Exception) {
                // 下载失败或被取消时要清理临时文件：否则残留会一直堆在分类目录里，既不进库也不清理
                part.delete()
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
            // 先写库再改名：**反过来做会留下孤儿**。
            // 先 rename 再 upsertLocked 的话，写库抛异常时文件已在正式目录、库里没有行，
            // 成为孤儿（要等下一次全量同步才捡回来），而本次仍计入 done（#161）。
            // 所以先写库：写库失败就删掉临时文件，不改名、不计数。
            val stamp = folderDateMillis(date) ?: System.currentTimeMillis()
            val entity =
                FileEntity(
                    relativePath = category + "/" + final.name,
                    name = name,
                    size = part.length(),
                    category = category,
                    // lastModified 只有一个含义：磁盘上这个文件的真实 mtime。
                    // 写取回日期会让「重建索引」把这一列改写成真实 mtime，缓存键随之漂移。
                    lastModified = part.lastModified(),
                    isImage = FileUtils.isImageFile(name),
                    extension = ext,
                    contentHash = null,
                    importedAt = stamp,
                    // 取回的文件按电脑上的日期目录回填入库日，热力图才不会把老文件堆到今天
                    importedDay = FileEntity.importedDayOf(stamp, stamp),
                )
            try {
                fileDao.upsertLocked(entity)
            } catch (e: Exception) {
                // 写库失败：临时文件删掉，正式名不建，避免出现「有文件、无索引行」的孤儿
                part.delete()
                throw e
            }
            if (!part.renameTo(final)) {
                // 写库成功但改名失败：把刚写的索引行撤掉，否则索引指向一个不存在的路径
                runCatching { fileDao.deleteByRelativePath(entity.relativePath) }
                part.delete()
                error(context.getString(R.string.transfer_write_cabinet_failed))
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
                        fileDao.updateContentHash(entity.relativePath, hash)
                    }
                }.onFailure {
                    PjmLogger.w("TransferViewModel", "取回文件补算指纹失败: " + finalFile.name)
                }
            }
        }

        override fun onCleared() {
            pollJob?.cancel()
            server.stop()
            // 快速通道是裸 TCP 长连接，不受 HTTP 超时管辖：
            // 不显式关掉要等对端断开或进程退出才释放。
            client.close()
            // 进程被杀不会走这里，但正常的 ViewModel 销毁要删掉令牌，
            // 避免外部私有目录长期残留可访问本服务的凭据。
            deleteTransferToken()
        }
    }
