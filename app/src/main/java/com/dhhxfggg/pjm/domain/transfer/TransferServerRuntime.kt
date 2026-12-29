package com.dhhxfggg.pjm.domain.transfer

import android.content.Context
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.db.FileDao
import com.dhhxfggg.pjm.data.db.TransferQueryDao
import com.dhhxfggg.pjm.domain.util.CabinetManager
import com.dhhxfggg.pjm.domain.util.CabinetPaths
import com.dhhxfggg.pjm.domain.util.FileUtils
import com.dhhxfggg.pjm.domain.util.PjmLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 传输服务自己那一份状态：服务是否在跑、电脑是否在线、电脑端文件夹清单。
 *
 * 推送/取回的进度仍属于 UI 流程，不塞进这里；这里只放「跨页面、跨入口」
 * 必须一致的事实。AI 设置能力读的也是这一份。
 */
data class TransferServerState(
    val running: Boolean = false,
    val starting: Boolean = false,
    val port: Int = 0,
    val pcOnline: Boolean = false,
    val pcRoot: String = "",
    val pcFs: String = "",
    val pcFree: Long = 0L,
    val pcTotal: Long = 0L,
    val folders: List<PcFolder> = emptyList(),
    val task: PcTask? = null,
    val checking: Boolean = false,
)

/**
 * 手机端传输服务的唯一所有者。
 *
 * ### 为什么从 TransferViewModel 里拿出来
 * 服务的生命周期原来挂在页面的 ViewModel 上：离开设置页就 stop，AI 在聊天页
 * 根本拿不到这个实例，也就无法执行「帮我打开传到电脑的开关」。
 * 服务、令牌、文件索引、电脑端轮询都必须活到用户主动关闭为止，
 * 所以它们属于应用级单例；ViewModel 只观察状态并驱动推送/取回流程。
 *
 * ### 线程
 * 启动/停止用 [Mutex] 串行化；轮询与索引刷新跑在应用级 scope 上，
 * 不依赖任何页面。服务本身仍只监听 127.0.0.1，安全边界不变。
 */
@Singleton
@OptIn(FlowPreview::class)
class TransferServerRuntime
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        val fileDao: FileDao,
        private val transferQueryDao: TransferQueryDao? = null,
    ) : TransferServerControl {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private val transition = Mutex()

        @Volatile
        private var manifest: List<CabinetManifestItem> = emptyList()

        @Volatile
        private var token: String? = null

        /**
         * 正在进行的传输活动数（推送 / 取回各自持有自己的份额）。
         *
         * 以前是单个布尔：推送与取回可以同时开始，先结束的一方把标志清零后，
         * AI 的 transfer.server 或其它入口就能在另一方仍在传输时停服并删掉令牌。
         */
        private val activityCount =
            java.util.concurrent.atomic
                .AtomicInteger(0)

        private val activityActive: Boolean get() = activityCount.get() > 0

        private var pollJob: Job? = null

        private val server =
            CabinetTransferServer(
                cabinetRoot = CabinetPaths.cabinetRoot(context),
                lightweightProvider = { manifest },
                preferredPort = 8787,
                authTokenProvider = { token },
            )

        fun triggerHashBackfill() {
            com.dhhxfggg.pjm.domain.util.FingerprintBackfill
                .start(context, fileDao)
        }

        internal fun fileDaoOrNull(): FileDao = fileDao

        internal fun transferQueryDaoOrNull(): TransferQueryDao? = transferQueryDao

        /** 推送/取回流程共用同一个客户端与令牌；页面不再自己创建一份 */
        val pcClient = PcLinkClient(authTokenProvider = { token })

        private val _state = MutableStateFlow(TransferServerState())
        override val state: StateFlow<TransferServerState> = _state.asStateFlow()

        private val refreshThrottle = RefreshThrottle()

        init {
            scope.launch {
                CabinetManager.refreshSignal.debounce(500).collect {
                    if (!_state.value.running) return@collect
                    val wait = refreshThrottle.delayBeforeNext(System.currentTimeMillis())
                    if (wait > 0L) kotlinx.coroutines.delay(wait)
                    if (_state.value.running && refreshThrottle.tryAcquire(System.currentTimeMillis())) {
                        try {
                            refreshFiles()
                        } finally {
                            refreshThrottle.release()
                        }
                    }
                }
            }
        }

        /**
         * 开/关服务。
         *
         * @return null 表示成功；非 null 是给用户/AI 看的失败原因。
         */
        override suspend fun setEnabled(enabled: Boolean): String? =
            transition.withLock {
                if (enabled) {
                    if (_state.value.running) return@withLock null
                    _state.value = _state.value.copy(starting = true)
                    refreshFiles()
                    val freshToken = UUID.randomUUID().toString().replace("-", "")
                    token = freshToken
                    writeToken(freshToken)
                    val ok = withContext(Dispatchers.IO) { server.start() }
                    if (!ok) {
                        deleteToken()
                        token = null
                        _state.value = _state.value.copy(starting = false)
                        return@withLock server.lastStartError
                            ?.takeIf { it.isNotBlank() }
                            ?: context.getString(R.string.transfer_start_port_busy)
                    }
                    _state.value =
                        _state.value.copy(
                            running = true,
                            starting = false,
                            port = server.port,
                        )
                    startPolling()
                    null
                } else {
                    if (activityActive) return@withLock context.getString(R.string.transfer_stop_before_close)
                    pollJob?.cancel()
                    pollJob = null
                    // 停服时一并释放客户端持有的快速通道长连接/空闲连接（进行中的传输由 markActivity 拦住到结束）
                    withContext(Dispatchers.IO) { runCatching { pcClient.close() } }
                    withContext(Dispatchers.IO) { server.stop() }
                    token = null
                    deleteToken()
                    _state.value = TransferServerState()
                    null
                }
            }

        /** 手动探测电脑端；返回给界面/AI 的一句话结果 */
        suspend fun probe(): String {
            if (_state.value.checking) return context.getString(R.string.transfer_checking_connection)
            _state.value = _state.value.copy(checking = true)
            val snapshot = withContext(Dispatchers.IO) { pcClient.state() }
            return if (snapshot == null) {
                _state.value = _state.value.copy(checking = false, pcOnline = false)
                context.getString(R.string.transfer_connect_fail)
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
                        task = snapshot.task,
                    )
                context.getString(
                    R.string.transfer_check_ok,
                    context.getString(if (snapshot.writable) R.string.transfer_writable else R.string.transfer_readonly),
                    FileUtils.formatFileSize(snapshot.free),
                )
            }
        }

        /** 推送/取回进行中时登记/释放一份活动份额，防止 AI/另外的入口把服务关掉。 */
        fun markActivity(active: Boolean) {
            if (active) {
                activityCount.incrementAndGet()
            } else {
                // 防误用：不应减成负数（负数会让 activityActive 永远为 false）。
                activityCount.updateAndGet { n -> (n - 1).coerceAtLeast(0) }
            }
        }

        /**
         * 刷新常驻轻量清单：分页（每页 1000）从数据库读轻量投影并立即转换为 CabinetManifestItem，
         * 既不把完整 FileEntity 全表留在内存，也不在刷新瞬间堆积十万个临时实体。
         */
        suspend fun refreshFiles() {
            val fresh =
                withContext(Dispatchers.IO) {
                    val out = ArrayList<CabinetManifestItem>()
                    val dao = transferQueryDao
                    if (dao != null) {
                        var afterId = 0L
                        while (true) {
                            val page = runCatching { dao.pageLightAll(afterId, 1000) }.getOrDefault(emptyList())
                            if (page.isEmpty()) break
                            afterId = page.last().id
                            for (r in page) {
                                out.add(
                                    CabinetManifestItem(
                                        relativePath = r.relativePath,
                                        name = r.name,
                                        displayName = r.name,
                                        size = r.size,
                                        category = r.category,
                                        lastModified = r.lastModified,
                                        importedAt = r.importedAt,
                                    ),
                                )
                            }
                            if (page.size < 1000) break
                        }
                    } else {
                        for (category in CabinetManager.CATEGORIES) {
                            val rows = runCatching { fileDao.getNameSizesByCategory(category) }.getOrDefault(emptyList())
                            for (ns in rows) {
                                out.add(CabinetManifestItem("$category/${ns.name}", ns.name, ns.name, ns.size, category, 0L, 0L))
                            }
                        }
                    }
                    out
                }
            manifest = fresh
            server.refreshIndex()
        }

        private fun startPolling() {
            pollJob?.cancel()
            pollJob =
                scope.launch {
                    while (isActive) {
                        val snapshot = withContext(Dispatchers.IO) { pcClient.state() }
                        if (!isActive || !_state.value.running) break
                        val current = _state.value
                        _state.value =
                            if (snapshot == null) {
                                current.copy(pcOnline = false, task = null)
                            } else {
                                current.copy(
                                    pcOnline = true,
                                    pcRoot = snapshot.root,
                                    pcFs = snapshot.fs,
                                    pcFree = snapshot.free,
                                    pcTotal = snapshot.total,
                                    folders = if (current.folders == snapshot.folders) current.folders else snapshot.folders,
                                    task = snapshot.task,
                                )
                            }
                        delay(POLL_INTERVAL_MS)
                    }
                }
        }

        private fun tokenFile(): File? = context.getExternalFilesDir(null)?.let { File(it, TOKEN_FILE_NAME) }

        /** 原子写令牌文件：电脑端可能在服务启动瞬间读取，避免读到半截内容 */
        private fun writeToken(token: String) {
            runCatching {
                // Android 11+ 上 adb shell 直接 cat /sdcard/Android/data/... 可能被权限拦截：
                // 同步写一份到内部 filesDir，电脑端可用 adb shell run-as <pkg> cat files/pjm_transfer_token 兜底读取。
                runCatching {
                    val internalDir = context.filesDir
                    if (!internalDir.exists()) internalDir.mkdirs()
                    File(internalDir, TOKEN_FILE_NAME).writeText(token)
                }
                val dir = context.getExternalFilesDir(null) ?: return
                if (!dir.exists()) dir.mkdirs()
                val target = File(dir, TOKEN_FILE_NAME)
                val tmp = File(dir, "$TOKEN_FILE_NAME.tmp")
                tmp.writeText(token)
                if (!tmp.renameTo(target)) {
                    target.writeText(token)
                    tmp.delete()
                }
            }.onFailure { PjmLogger.w(TAG, context.getString(R.string.transfer_token_write_failed), it) }
        }

        private fun deleteToken() {
            runCatching { tokenFile()?.delete() }
            runCatching { File(context.filesDir, TOKEN_FILE_NAME).delete() }
        }

        private companion object {
            const val TAG = "TransferServerRuntime"
            const val TOKEN_FILE_NAME = "pjm_transfer_token"
            const val POLL_INTERVAL_MS = 1200L
            const val MIN_REFRESH_INTERVAL_MS = 2_000L
        }
    }
