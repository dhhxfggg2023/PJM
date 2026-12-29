package com.dhhxfggg.pjm.domain.plugin.ipc

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.AiFailureMessages
import com.dhhxfggg.pjm.domain.plugin.PjmPlugin
import com.dhhxfggg.pjm.domain.plugin.PjmPluginHost
import com.dhhxfggg.pjm.domain.plugin.PjmPluginInstaller
import com.dhhxfggg.pjm.domain.plugin.PjmPluginManifest
import com.dhhxfggg.pjm.domain.plugin.PjmPluginManifestCodec
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.domain.util.UiText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * 主进程侧的远端插件代理（实现 [PjmPlugin] 接口，可直接传给 [com.dhhxfggg.pjm.domain.plugin.PjmPluginProvider]）。
 *
 * - 所有 `call` 都经 Binder 转发给隔离 `:plugin` 进程里的真实插件实例；
 * - 每次调用携带本实例对应的 [PjmPluginHost] Binder 桥，使插件的 `context.emit()`、HTTP、私有存储
 *   全部回到主进程执行，插件进程无法直接触碰 Keystore 或主进程内存对象；
 * - 隔离进程无应用 UID：DEX 由主进程以只读 [ParcelFileDescriptor] 传入（内存装载），
 *   大参数/大结果按 `chunk:`/`res:` 引用经 Binder 分片回调传递，全程不落盘；
 * - 若插件超时卡死并触发外层熔断，调用 [killRemoteProcess] 直接物理杀死 `:plugin` 进程，
 *   下次调用时自动重连一个全新的 `:plugin` 进程并重新加载插件实例；被主动杀死的连接不会在
 *   已超时的调用线程里自动重试（否则等于把卡死的调用换个进程再跑一遍）；
 * - `:plugin` 进程若自行崩溃（SIGSEGV / 未捕获异常），通过 `linkToDeath` 感知并自动解绑，
 *   下一次调用透明重连一次；业务异常（插件正常返回 `ok:false` 或抛异常）绝不重试，避免重复计费。
 */
class RemotePjmPlugin(
    context: Context,
    private val manifest: PjmPluginManifest,
    private val host: PjmPluginHost,
    private val processKiller: (Int) -> Unit = { pid -> Process.killProcess(pid) },
    private val connectTimeoutMs: Long = DEFAULT_CONNECT_TIMEOUT_MS,
    private val openTimeoutMs: Long = DEFAULT_OPEN_TIMEOUT_MS,
    /** 测试注入：替代真实的 `bindService` 连接；生产为 null 走系统 ServiceConnection */
    private val remoteConnector: (suspend () -> IPjmRemoteHost)? = null,
) : PjmPlugin {
    private val appContext = context.applicationContext
    private val lock = Any()
    private val connectMutex = Mutex()
    private val manifestJson: String = PjmPluginManifestCodec.encode(manifest)

    @Volatile private var remote: IPjmRemoteHost? = null
    private val connecting = AtomicReference<CompletableDeferred<IPjmRemoteHost>?>(null)

    /** 每次主动杀死远端进程都会递增：调用线程据此判断手里的连接是否是自己被熔断杀掉的 */
    private val connectionGeneration = AtomicLong(0)

    @Volatile private var closed = false

    /** 主进程内存中待传给远端的大参数来源（按调用线程隔离，无文件） */
    private val pendingArgs = ThreadLocal<RemoteIpcPayload.ArgsSource>()

    /** 当前活跃连接：测试注入的 remoteConnector 不经过 onServiceConnected，必须显式记录 */
    @Volatile private var activeApi: IPjmRemoteHost? = null

    private val resultReader: RemoteIpcPayload.ResultReader =
        object : RemoteIpcPayload.ResultReader {
            override fun readResultChunk(
                token: String,
                offset: Int,
                maxChars: Int,
            ): String = activeApi?.readResultChunk(token, offset, maxChars).orEmpty()

            override fun releaseResult(token: String) {
                runCatching { activeApi?.releaseResult(token) }
            }
        }

    private val contextBridge by lazy {
        PjmContextBridgeServer(
            host = host,
            argsSource = { pendingArgs.get() },
        )
    }

    private val connection =
        object : ServiceConnection {
            override fun onServiceConnected(
                name: ComponentName?,
                service: IBinder?,
            ) {
                val api = service?.let { IPjmRemoteHost.Stub.asInterface(it) }
                if (api == null) {
                    connecting.getAndSet(null)?.completeExceptionally(IllegalStateException("远端插件服务返回空 Binder"))
                    return
                }
                runCatching {
                    service.linkToDeath({ onRemoteDied(service) }, 0)
                }
                synchronized(lock) {
                    remote = api
                    activeApi = api
                }
                connecting.getAndSet(null)?.complete(api)
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                onRemoteDied(null)
            }
        }

    private fun onRemoteDied(deadBinder: IBinder?) {
        synchronized(lock) {
            val current = remote
            if (current != null && (deadBinder == null || current.asBinder() === deadBinder || !current.asBinder().isBinderAlive)) {
                remote = null
                activeApi = null
            }
        }
        PjmLogger.w(TAG, "插件进程连接断开：${manifest.id}")
    }

    override fun call(
        method: String,
        argsJson: String,
    ): String = invokeOnce(method, argsJson)

    private fun invokeOnce(
        method: String,
        argsJson: String,
        isRetry: Boolean = false,
    ): String {
        val api =
            try {
                requireRemoteSync()
            } catch (e: Exception) {
                if (!isRetry && isRecoverable(e) && runCatching { recoverConnection() }.getOrDefault(false)) {
                    return invokeOnce(method, argsJson, true)
                }
                throw e
            }
        val generation = connectionGeneration.get()
        val payload = RemoteIpcPayload.refForTransport(argsJson)
        val source = RemoteIpcPayload.newArgsSource(argsJson)
        val response =
            try {
                pendingArgs.set(source)
                api.invokePlugin(manifest.id, method, payload, contextBridge)
            } catch (e: Exception) {
                onRemoteDied(null)
                // 只有「进程真的死了」且不是被本次熔断主动杀掉的，才透明重连并重试一次
                if (!isRetry && isConnectionFailure(e) && connectionGeneration.get() == generation) {
                    disconnectLocal()
                    if (runCatching { recoverConnection() }.getOrDefault(false)) return invokeOnce(method, argsJson, true)
                }
                throw e
            } finally {
                pendingArgs.remove()
            }
        val decoded = RemoteIpcPayload.resolveResult(response, resultReader)
        val obj =
            runCatching { Json.parseToJsonElement(decoded).jsonObject }.getOrNull()
                ?: throw IllegalStateException("远端插件返回了无法解析的结果")
        val ok = (obj["ok"] as? JsonPrimitive)?.contentOrNull == "true"
        if (!ok) {
            val err = (obj["error"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val ui = (obj["ui"] as? JsonPrimitive)?.contentOrNull?.let(UiTextWire::decode)
            if (ui != null) throw RemotePluginUiException(ui)
            throw IllegalStateException(err.ifBlank { "远端插件调用失败" })
        }
        return (obj["result"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    }

    private fun isRecoverable(e: Exception): Boolean = e !is RemotePluginLoadException && e !is RemotePluginOpenTimeoutException

    private fun isConnectionFailure(e: Exception): Boolean = e is android.os.DeadObjectException || e is android.os.DeadSystemException

    private fun recoverConnection(): Boolean {
        disconnectLocal()
        return try {
            runBlocking { requireRemoteSuspend() }
            true
        } catch (e: Exception) {
            false
        }
    }

    /**
     * 预加载（在 PjmPluginManager 扫描阶段调用）：在 `:plugin` 进程装载插件。
     * 成功返回 null；失败返回类型化 [UiText] 原因（宿主原因走资源，远端失败原因原样透传）。
     */
    suspend fun preload(): UiText? =
        withContext(Dispatchers.IO) {
            try {
                requireRemoteSuspend()
                null
            } catch (e: RemotePluginLoadException) {
                e.uiText
            } catch (e: RemotePluginOpenTimeoutException) {
                AiFailureMessages.str(R.string.plugin_ui_remote_open_timeout)
            } catch (e: RemotePluginBindTimeoutException) {
                AiFailureMessages.str(R.string.plugin_ui_remote_bind_timeout)
            } catch (e: Exception) {
                PjmLogger.w(TAG, "远端插件服务不可用：${manifest.id} ${e.message}")
                AiFailureMessages.str(R.string.plugin_ui_remote_unavailable)
            }
        }

    /** 超时熔断时调用：物理杀死 `:plugin` 进程，使其中的死循环与僵尸线程立刻停止 */
    fun killRemoteProcess() {
        // 先让手里的旧连接失效：被熔断杀掉的调用线程不得把这次超时调用自动重试到新进程
        connectionGeneration.incrementAndGet()
        val api = synchronized(lock) { remote }
        killRemote(api)
    }

    private fun killRemote(api: IPjmRemoteHost?) {
        val pid = runCatching { api?.remotePid() }.getOrNull()
        PjmLogger.w(TAG, "杀死插件进程以终止卡死的插件：${manifest.id} pid=$pid")
        disconnectLocal()
        if (pid != null && pid > 0 && pid != Process.myPid()) {
            runCatching { processKiller(pid) }
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        val api = synchronized(lock) { remote }
        runCatching { api?.closePlugin(manifest.id) }
        disconnectLocal()
    }

    private fun disconnectLocal() {
        synchronized(lock) {
            remote = null
            activeApi = null
            runCatching { appContext.unbindService(connection) }
        }
    }

    private fun requireRemoteSync(): IPjmRemoteHost {
        synchronized(lock) { remote?.let { return it } }
        return runBlocking { requireRemoteSuspend() }
    }

    private suspend fun requireRemoteSuspend(): IPjmRemoteHost {
        closedCheck()
        synchronized(lock) { remote?.let { return it } }
        return connectMutex.withLock {
            synchronized(lock) { remote?.let { return@withLock it } }
            val api = remoteConnector?.invoke() ?: bindRemote()
            val opened =
                try {
                    openBounded(api)
                } catch (e: Exception) {
                    disconnectLocal()
                    throw e
                }
            val obj = runCatching { Json.parseToJsonElement(opened).jsonObject }.getOrNull()
            if ((obj?.get("ok") as? JsonPrimitive)?.contentOrNull != "true") {
                disconnectLocal()
                val ui = (obj?.get("ui") as? JsonPrimitive)?.contentOrNull?.let(UiTextWire::decode)
                throw RemotePluginLoadException(ui ?: AiFailureMessages.str(R.string.plugin_ui_remote_load_failed))
            }
            synchronized(lock) {
                remote = api
                activeApi = api
            }
            api
        }
    }

    private suspend fun bindRemote(): IPjmRemoteHost {
        val deferred = CompletableDeferred<IPjmRemoteHost>()
        connecting.set(deferred)
        val intent =
            Intent(appContext, RemotePluginHostService::class.java).apply {
                component = ComponentName(appContext, RemotePluginHostService::class.java)
            }
        val bound =
            try {
                appContext.bindService(intent, connection, Context.BIND_AUTO_CREATE)
            } catch (e: Exception) {
                connecting.set(null)
                throw e
            }
        if (!bound) {
            connecting.set(null)
            throw IllegalStateException("无法绑定 :plugin 插件服务")
        }
        return withTimeoutOrNull(connectTimeoutMs) { deferred.await() }
            ?: run {
                connecting.set(null)
                runCatching { appContext.unbindService(connection) }
                throw RemotePluginBindTimeoutException("绑定 :plugin 插件服务超时")
            }
    }

    /** 在独立守护线程上执行 openPlugin 并限时：坏插件在静态初始化/工厂里死循环也不能永久占住装载线程 */
    private fun openBounded(api: IPjmRemoteHost): String {
        val executor =
            Executors.newSingleThreadExecutor { r ->
                Thread(r, "pjm-plugin-open-${manifest.id}").apply { isDaemon = true }
            }
        try {
            return executor.submit(Callable { api.openPlugin(manifestJson, contextBridge, openDexFds()) }).get(openTimeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            // 卡在 create() 里的远端线程无法中断：直接杀掉整个 :plugin 进程
            connectionGeneration.incrementAndGet()
            killRemote(api)
            throw RemotePluginOpenTimeoutException("插件 ${manifest.id} 加载超时")
        } catch (e: ExecutionException) {
            val cause = e.cause
            if (cause is Exception) throw cause
            throw IllegalStateException(cause?.message ?: "插件加载失败", cause)
        } finally {
            executor.shutdownNow()
        }
    }

    /** 以只读 FD 把已安装 DEX 传给隔离进程；隔离进程没有应用 UID，不能直接读 filesDir。 */
    private fun openDexFds(): Array<ParcelFileDescriptor?>? {
        val dir = PjmPluginInstaller.inFilesDir(appContext.filesDir).dirOf(manifest.id)
        return manifest.dexFiles
            .map { name ->
                runCatching { ParcelFileDescriptor.open(File(dir, name), ParcelFileDescriptor.MODE_READ_ONLY) }.getOrNull()
            }.toTypedArray()
    }

    private fun closedCheck() {
        check(!closed) { "RemotePjmPlugin ${manifest.id} 已关闭" }
    }

    companion object {
        private const val TAG = "RemotePjmPlugin"
        const val DEFAULT_CONNECT_TIMEOUT_MS = 8_000L
        const val DEFAULT_OPEN_TIMEOUT_MS = 15_000L
    }
}

/** 远端把宿主 UiText 原样透传回主进程时使用的载体异常（携带类型化 UiText） */
class RemotePluginUiException(
    val uiText: UiText,
) : Exception("remote plugin ui error")

class RemotePluginLoadException(
    val uiText: UiText,
) : Exception("remote plugin load failed")

class RemotePluginBindTimeoutException(
    message: String,
) : Exception(message)

class RemotePluginOpenTimeoutException(
    message: String,
) : Exception(message)
