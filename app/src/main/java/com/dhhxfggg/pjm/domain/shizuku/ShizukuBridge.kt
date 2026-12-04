package com.dhhxfggg.pjm.domain.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import com.dhhxfggg.pjm.IFileBridgeService
import com.dhhxfggg.pjm.domain.util.PjmLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuProvider
import java.io.File

/**
 * Shizuku 桥接核心封装。
 *
 * 负责：
 * 1. Shizuku 服务可用性检测（pingBinder / getUid）
 * 2. 运行时授权流程（checkSelfPermission / requestPermission）
 * 3. UserService 生命周期管理（bindUserService / 自动重连）
 * 4. 高层文件操作 API（列目录 / 复制 / 删除 / 读文本），供 BiliBridge 调用
 *
 * 所有对 Android/data 的文件 I/O 都在 UserService（shell/root 身份）进程内执行。
 */
object ShizukuBridge {
    private const val TAG = "ShizukuBridge"
    private const val REQUEST_CODE = 10001

    /** Shizuku 管理器的包名（官方包名，用于检测是否已安装 + 定位 start.sh） */
    const val SHIZUKU_MANAGER_PKG = "moe.shizuku.privileged.api"

    /**
     * 存活探测的最小间隔（毫秒）。
     *
     * [isAvailable] 会在扫描的每个文件删除前被调用，一次几百个就是几百次 binder 往返。
     * 存活状态一秒内不会变，按这个间隔复用结论即可。
     */
    private const val LIVENESS_MIN_INTERVAL_MS = 2_000L

    private var appContext: Context? = null

    /** 上次做 Shizuku 存活探测的时刻：用于限流 */
    @Volatile
    private var lastLivenessAtMs = 0L

    /** 最近一次存活探测的结论 */
    @Volatile
    private var lastLiveness: Boolean = false

    /**
     * 授权状态机。
     */
    sealed class AuthState {
        /** Shizuku App 未安装 */
        data object NotInstalled : AuthState()

        /** 已安装但服务未运行（需在 Shizuku App 中启动） */
        data object NotRunning : AuthState()

        /** 服务运行中但 PJM 未获授权 */
        data object NoPermission : AuthState()

        /** 已授权就绪，可用 */
        data object Ready : AuthState()

        /** 进程为 root（uid=0），天然可用 */
        data object Root : AuthState()
    }

    private val _authState = MutableStateFlow<AuthState>(AuthState.NotInstalled)

    /** 暴露给 UI 观察的授权状态 */
    val authState: StateFlow<AuthState> = _authState.asStateFlow()

    // UserService 绑定状态
    private val _serviceReady = MutableStateFlow(false)
    val serviceReady: StateFlow<Boolean> = _serviceReady.asStateFlow()

    /**
     * UserService 的 AIDL 代理。
     *
     * 必须 @Volatile：写入发生在 ServiceConnection 回调（binder 线程）与 binderDeadListener，
     * 读取发生在 withService 及各文件操作的调用线程。没有 happens-before 时读线程可能
     * 一直看到 null，表现为「服务已连接但文件操作始终走回退路径」。
     */
    @Volatile
    private var boundService: IFileBridgeService? = null

    private val requestPermissionListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == REQUEST_CODE) {
                PjmLogger.i(TAG, "Permission result: granted=$grantResult")
                refreshState()
            }
        }

    private val binderReceivedListener =
        Shizuku.OnBinderReceivedListener {
            PjmLogger.i(TAG, "Binder received, refreshing state")
            refreshState()
        }

    private val binderDeadListener =
        Shizuku.OnBinderDeadListener {
            PjmLogger.i(TAG, "Binder dead, clearing state")
            _authState.value = AuthState.NotRunning
            _serviceReady.value = false
            boundService = null
            // 必须显式解绑：Shizuku 侧仍保留上一次的 UserService 记录，
            // 不解除就再次 bindUserService 会拿到一个不再回调 onServiceConnected 的僵尸连接，
            // 表现为「Shizuku 重启后必须杀掉 App 才能恢复文件访问」。
            val args = userServiceArgs
            if (args != null) {
                runCatching { Shizuku.unbindUserService(args, serviceConnection, true) }
            }
        }

    /** Shizuku 13.x 使用标准 android.content.ServiceConnection */
    private val serviceConnection =
        object : ServiceConnection {
            override fun onServiceConnected(
                name: ComponentName?,
                service: IBinder?,
            ) {
                PjmLogger.i(TAG, "UserService connected: $name")
                boundService = service?.let { IFileBridgeService.Stub.asInterface(it) }
                _serviceReady.value = boundService != null
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                PjmLogger.i(TAG, "UserService disconnected: $name")
                boundService = null
                _serviceReady.value = false
            }
        }

    private var userServiceArgs: Shizuku.UserServiceArgs? = null

    /**
     * 初始化：注册监听器并刷新状态。在 Application.onCreate 调用。
     */
    fun init(context: Context) {
        appContext = context.applicationContext
        try {
            ShizukuProvider.enableMultiProcessSupport(false)
        } catch (_: Throwable) {
        }

        Shizuku.addRequestPermissionResultListener(requestPermissionListener)
        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)

        // 判断是否已安装 Shizuku 管理器
        val installed =
            try {
                context.packageManager.getPackageInfo(SHIZUKU_MANAGER_PKG, 0)
                true
            } catch (_: PackageManager.NameNotFoundException) {
                false
            }
        if (!installed) {
            _authState.value = AuthState.NotInstalled
            // Shizuku 没装不代表内置特权服务没在跑：它不依赖 Shizuku。
            // 这里探一次，把内置服务的可用性填进缓存，扫描的第一轮就能用上。
            EmbeddedPrivilegedIo.probeInBackground(appContext ?: context)
            return
        }
        refreshState()
        // 同样先把内置服务探一次：扫描引擎的特权删除门禁读的就是这份缓存，
        // 冷启动时它是空的，门禁永远不放行，内置特权服务这条回退分支等于不存在。
        EmbeddedPrivilegedIo.probeInBackground(appContext ?: context)
    }

    /**
     * 刷新当前授权状态。
     */
    fun refreshState() {
        val state =
            try {
                if (!Shizuku.pingBinder()) {
                    AuthState.NotRunning
                } else {
                    when {
                        Shizuku.getUid() == 0 -> AuthState.Root
                        Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> AuthState.Ready
                        else -> AuthState.NoPermission
                    }
                }
            } catch (e: Throwable) {
                PjmLogger.e(TAG, "refreshState failed", e)
                AuthState.NotInstalled
            }
        _authState.value = state
        if (state == AuthState.Ready || state == AuthState.Root) {
            bindService()
        }
    }

    /**
     * 发起授权请求（需在 UI 线程/Activity 上下文调用）。
     */
    fun requestPermission() {
        try {
            if (Shizuku.shouldShowRequestPermissionRationale()) {
                PjmLogger.i(TAG, "Permission rationale should be shown")
            }
            Shizuku.requestPermission(REQUEST_CODE)
        } catch (e: Exception) {
            PjmLogger.e(TAG, "requestPermission failed", e)
        }
    }

    private fun bindService() {
        if (boundService != null || _serviceReady.value) return
        val ctx = appContext ?: return
        val args =
            userServiceArgs
                ?: Shizuku
                    .UserServiceArgs(
                        ComponentName(ctx, FileBridgeService::class.java),
                    ).daemon(false)
                    .processNameSuffix("file_bridge")
                    .version(1)
                    .also { userServiceArgs = it }
        try {
            Shizuku.bindUserService(args, serviceConnection)
        } catch (e: Exception) {
            PjmLogger.e(TAG, "bindService failed", e)
        }
    }

    /**
     * 在服务可用时执行操作，返回结果或 null。
     */
    private suspend fun <T> withService(block: (IFileBridgeService) -> T?): T? {
        var service = boundService
        if (service == null) {
            bindService()
            // 原写法 `repeat(20) { if (boundService != null) return@repeat; delay(100) }`
            // 中的 `return@repeat` 只结束【本次迭代】，并不能跳出循环 —— 服务在 100ms 内
            // 绑定成功时仍会空转满 2 秒，每次冷启动的文件操作都要白等。
            var waited = 0
            while (boundService == null && waited < 20) {
                kotlinx.coroutines.delay(100)
                waited++
            }
            service = boundService
        }
        if (service == null) return null
        return try {
            block(service)
        } catch (e: Exception) {
            PjmLogger.e(TAG, "Service call failed", e)
            null
        }
    }

    // ============ 高层文件 API（供 BiliBridge 调用） ============
    // 统一入口：优先内置特权服务（无需 Shizuku App），其次 Shizuku API，最后返回 null。

    /** 简易文件信息（复用 EmbeddedPrivilegedIo.FileInfo） */
    typealias FileInfo = EmbeddedPrivilegedIo.FileInfo

    /**
     * 列出目录内容（shell 身份）。
     * 优先内置服务，其次 Shizuku。
     *
     * 协议：AIDL 返回的每一项是 `类型<NUL>文件名<NUL>字节数`（类型为 `D`/`F`）。
     * 分隔符用 NUL 而不是 `|`：`|` 是合法文件名字符，用它切分会在文件名含 `|` 时
     * 静默解析错（路径被截断、大小变 0），且不会报错。
     */
    suspend fun listFiles(
        context: Context,
        path: String,
    ): List<FileInfo>? =
        withContext(Dispatchers.IO) {
            // 内置模式先过可用性缓存；不可用时直接回退，避免目录列表请求白等普通命令超时
            val ctx = appContext ?: context
            val embeddedResult =
                if (EmbeddedPrivilegedIo.isAvailable(ctx)) EmbeddedPrivilegedIo.listFiles(ctx, path) else null
            if (embeddedResult != null) return@withContext embeddedResult
            // Shizuku 回退
            withService { svc ->
                svc.listFiles(path)?.mapNotNull { line ->
                    try {
                        val parts = line.split('\u0000')
                        if (parts.size >= 2) {
                            FileInfo(parts[1], parts.getOrNull(2)?.toLongOrNull() ?: 0L, parts[0] == "D")
                        } else {
                            null
                        }
                    } catch (_: Exception) {
                        null
                    }
                }
            }
        }

    /**
     * 递归查找目录下所有文件，返回 **路径 → 字节数**（shell 身份，用于扫描 B 站缓存）。
     *
     * 返回 size 是刻意为之：调用方要按体积挑文件，若只给路径，
     * 它就只能逐个文件再查一遍体积 —— 每次都是一轮 IPC。详见
     * [EmbeddedPrivilegedIo.walkFiles]。
     */
    suspend fun walkFiles(
        context: Context,
        path: String,
        maxDepth: Int = 8,
    ): Map<String, Long> =
        withContext(Dispatchers.IO) {
            val ctx = appContext ?: context
            // 内置模式优先
            if (EmbeddedPrivilegedIo.isAvailable(ctx)) {
                return@withContext EmbeddedPrivilegedIo.walkFiles(ctx, path, maxDepth)
            }
            val results = LinkedHashMap<String, Long>()

            suspend fun walk(
                p: String,
                depth: Int,
            ) {
                if (depth > maxDepth) return
                val entries = listEntriesViaService(p) ?: return
                for (e in entries) {
                    val full = "$p/${e.name}"
                    if (e.isDirectory) {
                        walk(full, depth + 1)
                    } else {
                        results[full] = e.size
                    }
                }
            }
            walk(path, 0)
            results
        }

    /** 供内部递归使用的列表目录（suspend，经特权服务 IPC；不阻塞线程） */
    private suspend fun listEntriesViaService(path: String): List<FileInfo>? =
        withService { svc ->
            svc.listFiles(path)?.mapNotNull { line ->
                try {
                    val parts = line.split('\u0000')
                    if (parts.size >= 2) {
                        FileInfo(parts[1], parts.getOrNull(2)?.toLongOrNull() ?: 0L, parts[0] == "D")
                    } else {
                        null
                    }
                } catch (_: Exception) {
                    null
                }
            }
        }

    /**
     * 复制文件到目标路径（shell 身份）。
     * @return 复制的字节数，失败返回 -1
     */
    suspend fun copyFile(
        context: Context,
        srcPath: String,
        destPath: String,
    ): Long =
        withContext(Dispatchers.IO) {
            val ctx = appContext ?: context
            // 内置模式优先
            if (EmbeddedPrivilegedIo.isAvailable(ctx)) {
                return@withContext EmbeddedPrivilegedIo.copyFile(ctx, srcPath, destPath)
            }
            // 主进程用真实 Context 取 external-files 根，传给 shell 进程做落点校验：
            // 多用户/work profile/双开下路径不再是硬编码的 /storage/emulated/0/...。
            val allowedRoot = ctx.getExternalFilesDir(null)?.absolutePath.orEmpty()
            withService { it.copyFile(srcPath, destPath, allowedRoot) } ?: -1
        }

    /**
     * 删除文件或目录（shell 身份，递归）。
     */
    suspend fun deletePath(
        context: Context,
        path: String,
    ): Boolean =
        withContext(Dispatchers.IO) {
            val ctx = appContext ?: context
            // 内置模式优先
            if (EmbeddedPrivilegedIo.isAvailable(ctx)) {
                return@withContext EmbeddedPrivilegedIo.deletePath(ctx, path)
            }
            withService { it.deletePath(path) } ?: false
        }

    /**
     * 检查路径是否存在。
     */
    suspend fun exists(
        context: Context,
        path: String,
    ): Boolean =
        withContext(Dispatchers.IO) {
            val ctx = appContext ?: context
            // 内置模式优先
            if (EmbeddedPrivilegedIo.isAvailable(ctx)) {
                return@withContext EmbeddedPrivilegedIo.exists(ctx, path)
            }
            withService { it.exists(path) } ?: false
        }

    /**
     * 读取小文本文件（shell 身份）。
     */
    suspend fun readTextFile(
        context: Context,
        path: String,
    ): String? =
        withContext(Dispatchers.IO) {
            val ctx = appContext ?: context
            // 内置模式优先
            if (EmbeddedPrivilegedIo.isAvailable(ctx)) {
                return@withContext EmbeddedPrivilegedIo.readTextFile(ctx, path)
            }
            withService { it.readTextFile(path) }
        }

    /**
     * 将 Android/data 下的文件复制到应用 cacheDir（主进程可读）。
     * @return 复制后的本地文件，失败返回 null
     */
    suspend fun copyToCache(
        context: Context,
        srcPath: String,
    ): File? =
        withContext(Dispatchers.IO) {
            val ctx = appContext ?: context
            // 内置模式优先：复制到双方共享目录（外部私有目录，shell 可写）
            if (EmbeddedPrivilegedIo.isAvailable(ctx)) {
                return@withContext EmbeddedPrivilegedIo.copyToShared(ctx, srcPath)
            }
            // Shizuku 模式：UserService 以 shell 身份运行，可写 cacheDir 吗？不行——同样用共享目录
            val externalDir = context.getExternalFilesDir(null) ?: return@withContext null
            val tmpDir = File(externalDir, "tmp").apply { mkdirs() }
            val srcName = srcPath.substringAfterLast('/')
            val dest = File(tmpDir, "shizuku_${System.nanoTime()}_$srcName")
            val copied = copyFile(context, srcPath, dest.absolutePath)
            if (copied > 0 && dest.exists()) {
                dest
            } else {
                dest.delete()
                null
            }
        }

    /**
     * 判断当前是否处于可用状态（内置特权服务 或 Shizuku 任一可用）。
     *
     * ## 为什么不能只看缓存
     * 旧实现只有两条判据：内置服务的 TTL 缓存，以及 Shizuku 已授权且 UserService 已绑定。
     * 但那条缓存**只由** [EmbeddedPrivilegedIo.isAvailable] 填写，而调用它的特权删除路径
     * 先要通过本函数的门禁 —— 要填缓存必须先过门禁，要过门禁必须先有缓存，
     * 冷启动下缓存永远是空的，内置特权服务这条回退分支永远进不去。
     *
     * 现在改成三条独立判据，任何一条成立就算可用：
     *  1. 内置服务的 TTL 缓存（快路径，命中即返回）；
     *  2. Shizuku 侧的内存态：已授权或 root，**且** UserService 真的绑上了；
     *  3. Shizuku 服务端的实时存活探测（pingBinder），不依赖任何缓存。
     *
     * 第 3 条能独立成立，是因为 [authState] 由 [refreshState] 依据 pingBinder 更新，
     * 而 refreshState 在初始化、权限回调、binder 回调时都会跑：用户一授权，状态立刻变 Ready，
     * 不必等 UserService 绑定完成（绑定是异步的，慢一拍很正常）。
     * 绑定确实失败时真正的文件操作仍会失败，但那时用户已经能在界面上看到 Shizuku 状态，
     * 不该再被「受限」提示挡在门外。
     */
    fun isAvailable(): Boolean {
        // 实际文件操作优先走内置特权服务，受限判定必须把它算进来；
        // 这里只读 TTL 缓存，不发 IPC，可在通知构建和每轮扫描开头安全调用。
        if (EmbeddedPrivilegedIo.cachedAvailable()) return true
        // Shizuku 必须「已授权且 UserService 真的绑上了」才算可用：
        // authState=Ready 但 bindService 失败时 boundService 为空，文件照样读不到。
        val shizukuReady = _authState.value == AuthState.Ready || _authState.value == AuthState.Root
        if (shizukuReady && _serviceReady.value) return true
        // 兜底：直接问 Shizuku 服务端「你还活着吗」。这是一次极轻量的 IPC，
        // 不经过文件队列，也不依赖任何缓存，冷启动后第一次判断就能拿到真实答案。
        if (shizukuReady && isShizukuAlive()) return true
        // 内置服务那条路：缓存没填上时在后台探一次，把结论补进缓存。
        // 这里**不能**同步等：探测要写请求文件再轮询响应，最长 1.5 秒，
        // 而本函数在每轮扫描开头都会被调用。
        appContext?.let { EmbeddedPrivilegedIo.probeInBackground(it) }
        return false
    }

    /**
     * Shizuku 服务端是否还活着（一次极轻量的存活探测）。
     *
     * Shizuku.pingBinder 只发一个 ping 报文并等回包，不涉及文件、不涉及权限，
     * 因此可以安全地在只读判定路径上调用。
     */
    private fun isShizukuAlive(): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastLivenessAtMs < LIVENESS_MIN_INTERVAL_MS) return lastLiveness
        lastLivenessAtMs = now
        val alive =
            try {
                Shizuku.pingBinder()
            } catch (e: Throwable) {
                PjmLogger.w(TAG, "Shizuku 存活探测失败: " + (e.message ?: ""))
                false
            }
        lastLiveness = alive
        return alive
    }

    /**
     * 判断内置特权服务（无需 Shizuku App）是否可用。
     */
    suspend fun isEmbeddedAvailable(context: Context): Boolean {
        val ctx = appContext ?: context
        return EmbeddedPrivilegedIo.isAvailable(ctx)
    }
}
