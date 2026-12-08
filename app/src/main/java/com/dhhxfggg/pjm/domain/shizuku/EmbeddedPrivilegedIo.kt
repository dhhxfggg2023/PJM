package com.dhhxfggg.pjm.domain.shizuku

import android.content.Context
import android.os.Build
import android.os.UserManager
import com.dhhxfggg.pjm.domain.util.PjmLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/**
 * 内置特权服务客户端（文件队列模式）。
 *
 * 与 [FileServerMain]（app_process + adb 以 shell 身份启动）通过
 * 共享目录中的请求/响应文件通信，访问 Android/data。
 *
 * 为何不用 socket：Android 14 SELinux 禁止 untrusted_app 连接 shell 域
 * 监听的 TCP 端口（EPERM）。文件队列双方都可读写，绕开限制。
 */
object EmbeddedPrivilegedIo {
    private const val TAG = "EmbeddedPrivilegedIo"
    private const val AUTH_TOKEN = "pjm_privileged_v1"
    private const val REQ_PREFIX = "req_"
    private const val RESP_PREFIX = "resp_"

    /**
     * 请求临时文件的前缀。**刻意不以 `req_` 开头** —— 服务端按 `req_*.txt` 判定
     * 待处理请求，若临时文件也叫 `req_<seq>.tmp`，会被服务端当成半成品请求处理并删除，
     * 随后的 renameTo 就失败了，客户端只能空等到超时。
     */
    private const val TMP_PREFIX = "tmp_"

    /** 等待响应超时（毫秒）：普通命令 15s；删除/复制大文件（GB 级）用长超时 180s */
    private const val RESPONSE_TIMEOUT = 15000L
    private const val DELETE_RESPONSE_TIMEOUT = 180000L
    private const val COPY_RESPONSE_TIMEOUT = 180000L

    /**
     * 探测专用短超时：ping 只判断「通道此刻能否响应」，不需要等普通命令的 15s。
     * B 站扫描一次会询问多次可用性，长超时会让服务已死时每次都卡满 15 秒。
     */
    private const val PING_TIMEOUT = 1500L
    private const val POLL_INTERVAL = 100L

    /**
     * 可用性缓存的有效期。成功只信任 30s，失败只信任 60s：
     * 服务刚启动时失败可能是竞态，太久才重试会拖慢整个导入；
     * 成功后长时间复用又会在服务崩溃后继续发注定超时的请求。
     */
    private const val AVAILABLE_TTL_MS = 30_000L
    private const val UNAVAILABLE_TTL_MS = 60_000L

    /**
     * 后台探测的最小间隔（毫秒）。
     *
     * 探测本身要写请求文件再轮询响应，服务没在跑时每次都要等满 PING_TIMEOUT。
     * 而 [probeInBackground] 可能被高频调用（扫描每删一个文件都会问一次可用性），
     * 不限流就是几十上百次文件队列往返。
     */
    private const val PROBE_MIN_INTERVAL_MS = 15_000L

    @Volatile
    private var cachedAvailable: Boolean? = null

    @Volatile
    private var cachedAtMs = 0L

    /** 上次发起后台探测的时刻：用于限流 */
    @Volatile
    private var lastProbeStartedAtMs = 0L

    /**
     * 后台探测用的作用域。
     *
     * 独立于界面生命周期：探测必须在没有任何界面打开时也能跑，
     * 否则缓存永远填不上，「内置特权服务可用」这件事就没人知道。
     * Dispatchers.IO 的线程是守护线程，不会把进程吊住。
     */
    private val probeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // 并发请求若只用毫秒 + 随机数生成 seq，同毫秒会碰撞并让服务端按重复请求丢弃。
    private val seqCounter = AtomicLong(0)

    /**
     * 供主线程/同步路径读取的最近一次探测结果。
     *
     * 受限通知的判定不能发起 IPC（会在扫描每轮开头调用），但文件操作实际优先走
     * 本通道，若只看 Shizuku 授权态会误报「受限」。缓存 TTL 内的值足够近似：
     * 服务刚起/刚死时的短暂误差，由下一轮异步 isAvailable() 修正。
     */
    fun cachedAvailable(): Boolean = cachedAvailable == true && System.currentTimeMillis() - cachedAtMs < AVAILABLE_TTL_MS

    /**
     * 后台探一次可用性，把结论写进缓存；不阻塞调用方。
     *
     * ## 为什么需要它
     * 缓存（[cachedAvailable]）只由挂起的 [isAvailable] 填写，而调用它的路径
     * —— 扫描里的特权删除 —— 往往先被 `ShizukuBridge.isAvailable()` 这道门禁拦下。
     * 门禁在前、探测在后，就成了「要填缓存必须先通过门禁，要通过门禁必须先有缓存」的死结：
     * 冷启动后缓存永远是空的，内置特权服务这条回退分支永远进不去。
     *
     * 这里主动探一次，打破这个死结；探测在后台线程进行，调用方不受影响。
     *
     * 限流 [PROBE_MIN_INTERVAL_MS]：内部服务刚启动时可能连着失败几次，
     * 不限流就会变成连续几十次注定超时的往返。
     */
    fun probeInBackground(context: Context) {
        // 单元测试（Robolectric）里不做后台探测：探测要写请求文件再轮询响应，
        // 每个用例都白等 1.5 秒，还会在临时目录里留下文件。
        // 内置特权服务要真的 shell 进程才能跑，测试里也测不到什么。
        if (Build.FINGERPRINT.contains("robolectric")) return
        val now = System.currentTimeMillis()
        if (now - lastProbeStartedAtMs < PROBE_MIN_INTERVAL_MS) return
        lastProbeStartedAtMs = now
        probeScope.launch {
            runCatching { probeNow(context) }
                .onFailure { PjmLogger.w(TAG, "后台可用性探测失败: " + (it.message ?: "")) }
        }
    }

    /** 简易文件信息 */
    data class FileInfo(
        val name: String,
        val size: Long,
        val isDirectory: Boolean,
    )

    /**
     * 获取共享 IO 目录（app 外部私有目录下，shell 也可读写）。
     */
    private fun ioDir(context: Context): File {
        val base = context.getExternalFilesDir(null) ?: return File(context.filesDir, "io_fallback")
        return File(base, FileServerMain.IO_DIR_NAME).apply { mkdirs() }
    }

    /**
     * 获取服务端启动脚本所在目录（用于 start.sh 定位 IO 目录）。
     */
    fun getIoDirAbsolutePath(context: Context): String = ioDir(context).absolutePath

    /**
     * 执行一条命令，返回响应行。
     * @param timeoutMs 自定义超时（删除大目录时用长超时）
     */
    private suspend fun exec(
        context: Context,
        vararg args: String,
        timeoutMs: Long = RESPONSE_TIMEOUT,
    ): String? =
        withContext(Dispatchers.IO) {
            val dir = ioDir(context)
            val seq = "${System.currentTimeMillis()}_${seqCounter.incrementAndGet()}"
            val reqFile = File(dir, "${REQ_PREFIX}$seq.txt")
            val respFile = File(dir, "${RESP_PREFIX}$seq.txt")

            try {
                // 写请求（原子）
                // 临时文件名**刻意不以 `req_` 开头**：服务端按 `req_*.txt` 判定请求，
                // 若临时文件也叫 `req_xxx.tmp`，服务端会把半成品当请求处理并把它删掉，
                // 导致随后的 renameTo 失败、客户端空等 15 秒超时。（服务端也已收紧判定）
                val tmpReq = File(dir, "$TMP_PREFIX$seq")
                val body = AUTH_TOKEN + "\n" + args.joinToString("\t") + "\n"
                tmpReq.writeText(body)
                // 服务端按 req_*.txt 认领请求，直写目标文件会让它读到半截参数；
                // 只能用原子 rename 发布。连续失败就放弃，避免半成品操作。
                if (!publishRequest(tmpReq, reqFile, body)) {
                    PjmLogger.w(TAG, "请求文件发布失败，放弃: " + args.firstOrNull())
                    return@withContext null
                }

                // 等待响应
                val deadline = System.currentTimeMillis() + timeoutMs
                while (System.currentTimeMillis() < deadline) {
                    if (respFile.exists()) {
                        val resp = respFile.readText().trim()
                        respFile.delete()
                        return@withContext resp
                    }
                    delay(POLL_INTERVAL)
                }
                // 超时后请求可能仍被服务端拾取，必须清掉请求与响应文件；
                // 否则队列里堆积无人读取的响应，后续请求也会被拖慢。
                deleteQuietly(reqFile)
                deleteQuietly(respFile)
                // ### 为什么探测超时要降级成 D 级日志
                // 「服务没在跑」是最常见的正常状态（用户根本没启动这个功能），
                // 用 W 级记录会让日志里充满「错误」，把真正的问题淹掉 ——
                // 这条噪声还会被当成唯一的警告重点分析一遍，而它其实什么都不用做。
                // 只有**非探测**命令超时才值得 W。
                if (args.firstOrNull() == "ping") {
                    PjmLogger.d(TAG, "探测超时（服务未运行）：" + timeoutMs + "ms")
                } else {
                    PjmLogger.w(TAG, "请求超时（" + timeoutMs + "ms），已清理请求文件: " + args.firstOrNull())
                }
                null
            } catch (e: Exception) {
                PjmLogger.e(TAG, "exec failed: ${args.firstOrNull()}", e)
                try {
                    reqFile.delete()
                    respFile.delete()
                } catch (_: Exception) {
                }
                null
            }
        }

    /**
     * 把已写好的临时请求文件原子地发布成 `req_*.txt`。
     *
     * rename 失败时**不**退回直接写 reqFile：直写过程中服务端可能读到半截请求。
     * 这里重写一次 tmp 再 rename（典型失败原因是并发清理/目录项状态异常），
     * 两次都失败就返回 false，由调用方放弃并清理。
     */
    private fun publishRequest(
        tmpReq: File,
        reqFile: File,
        body: String,
    ): Boolean {
        if (tmpReq.renameTo(reqFile)) return true
        tmpReq.writeText(body)
        if (tmpReq.renameTo(reqFile)) return true
        deleteQuietly(tmpReq)
        return false
    }

    private fun deleteQuietly(file: File) {
        runCatching { file.delete() }
    }

    /**
     * 检测内置特权服务是否在线，结果按 TTL 缓存。
     *
     * ping 本身也是一次跨进程文件队列往返，B 站目录遍历原来对同一服务反复探测，
     * 每次都要创建请求文件并等待轮询；缓存后只在 TTL 到期时付这笔开销。
     */
    suspend fun isAvailable(context: Context): Boolean {
        val cached = cachedAvailable
        if (cached != null && System.currentTimeMillis() - cachedAtMs < if (cached) AVAILABLE_TTL_MS else UNAVAILABLE_TTL_MS) {
            return cached
        }
        return probeNow(context)
    }

    /**
     * 立刻探一次（忽略 TTL）并更新缓存。
     *
     * 后台探测用它：内部服务是用户随时可以启动的，
     * 「上一次探测失败」的结论只对 TTL 那一段时间成立，到期后必须重新问。
     */
    private suspend fun probeNow(context: Context): Boolean {
        val available = exec(context, "ping", timeoutMs = PING_TIMEOUT) == "OK\tpong"
        cachedAvailable = available
        cachedAtMs = System.currentTimeMillis()
        return available
    }

    /**
     * 供单测与进程内状态重置：服务重启或脚本重新安装后必须让旧缓存立即失效。
     */
    internal fun resetAvailabilityForTest() {
        cachedAvailable = null
        cachedAtMs = 0L
        // 限流计时器也要清：否则单测里紧接着调 probeInBackground 会被限流挡掉，
        // 测不出「探测确实发出去了」。
        lastProbeStartedAtMs = 0L
    }

    /**
     * 列目录也先过可用性判断：服务不可用时立即返回 null，避免白白等满普通命令的 15s 超时。
     */
    suspend fun listFiles(
        context: Context,
        path: String,
    ): List<FileInfo>? {
        if (!isAvailable(context)) return null
        val resp = exec(context, "list", path) ?: return null
        if (!resp.startsWith("OK\t")) return null
        val data = resp.removePrefix("OK\t")
        if (data.isEmpty()) return emptyList()
        return parseListResponse(data)
    }

    /**
     * 解析 list 通道的响应体：每行一项，字段用 **NUL** 分隔（`类型 NUL 文件名 NUL 字节数`）。
     *
     * 为什么不能用 `|`：`|` 是**合法文件名字符**，名字里出现它时按 `|` 切分会静默截断
     * 路径、把大小读成 0，且不抛任何异常 —— 表现是「目录里有这个文件，但扫描永远漏掉」。
     * NUL 是 POSIX 文件名中唯一不可能出现的字节。walk 通道与 AIDL 通道也都用它，
     * 三个通道必须一致，否则同一次扫描在不同通道上会解释出不同的字段。
     *
     * 抽成 internal 函数是为了可测：分隔符这类错误在真机上极难复现。
     */
    internal fun parseListResponse(payload: String): List<FileInfo> {
        if (payload.isEmpty()) return emptyList()
        return payload
            .lineSequence()
            .mapNotNull { line ->
                if (line.isEmpty()) return@mapNotNull null
                runCatching {
                    val parts = line.split('\u0000')
                    if (parts.size >= 2) FileInfo(parts[1], parts.getOrNull(2)?.toLongOrNull() ?: 0L, parts[0] == "D") else null
                }.getOrNull()
            }.toList()
    }

    suspend fun copyFile(
        context: Context,
        srcPath: String,
        destPath: String,
    ): Long {
        if (!isAvailable(context)) return -1
        // 大视频 m4s 复制耗时可超过普通超时；按长任务等待，避免上层误判失败后
        // 回退到 Android 15 上会被拒绝的 file:// 路径。
        val resp = exec(context, "copy", srcPath, destPath, timeoutMs = COPY_RESPONSE_TIMEOUT) ?: return -1
        return if (resp.startsWith("OK\t")) resp.removePrefix("OK\t").toLongOrNull() ?: -1 else -1
    }

    suspend fun deletePath(
        context: Context,
        path: String,
    ): Boolean {
        if (!isAvailable(context)) return false
        // 递归删除大目录可能远超普通超时，按长任务等待才能区分真失败与耗时。
        val resp = exec(context, "delete", path, timeoutMs = DELETE_RESPONSE_TIMEOUT) ?: return false
        return resp == "OK\ttrue"
    }

    suspend fun exists(
        context: Context,
        path: String,
    ): Boolean {
        if (!isAvailable(context)) return false
        val resp = exec(context, "exists", path) ?: return false
        return resp == "OK\ttrue"
    }

    suspend fun readTextFile(
        context: Context,
        path: String,
    ): String? {
        if (!isAvailable(context)) return null
        val resp = exec(context, "read", path) ?: return null
        return if (resp.startsWith("OK\t")) resp.removePrefix("OK\t") else null
    }

    /**
     * 递归收集目录下所有文件，返回 **路径 → 字节数**。
     *
     * ## 为什么返回 size（重要）
     * 服务端一次遍历已经带回 size，若只返回路径，调用方就只能逐个文件重新查询体积。
     * BiliBridge 要按体积挑出最大的视频/音频 m4s，每次额外查询都是一轮完整 IPC，下限是
     * [POLL_INTERVAL]（100ms）。大批量目录因此会多出成倍的往返次数。
     *
     * 手里已有的信息就不要再跨进程问第二遍。
     *
     * ## 实现
     * 优先走服务端 `walk` 指令 —— **整棵树一次 IPC**。如果树大到一次响应装不下
     * （服务端返回 ERR，见 `WALK_MAX_ENTRIES`），退回逐目录遍历；回退路径同样保留 size。
     */
    suspend fun walkFiles(
        context: Context,
        path: String,
        maxDepth: Int = 8,
    ): Map<String, Long> {
        val batch = walkOnce(context, path, maxDepth)
        if (batch != null) return batch
        return walkPerDirectory(context, path, maxDepth)
    }

    /** 走 `walk` 指令一次拿全树；服务端不支持或树太大时返回 null（交由回退处理） */
    private suspend fun walkOnce(
        context: Context,
        path: String,
        maxDepth: Int,
    ): Map<String, Long>? {
        val resp = exec(context, "walk", path, maxDepth.toString()) ?: return null
        if (!resp.startsWith("OK\t")) {
            PjmLogger.w(TAG, "walk 未成功，退回逐目录遍历: ${resp.take(120)}")
            return null
        }
        val payload = resp.removePrefix("OK\t")
        return parseWalkResponse(payload)
    }

    /**
     * 解析 `walk` 响应体：每行一项 `F<NUL>绝对路径<NUL>字节数`。
     *
     * 抽出来是为了可测 —— 分隔符嵌套是最容易写错且真机上不易发现的地方。
     *
     * ## 为什么用 NUL 而不是 `|`
     * `|` 是合法文件名字符，路径里出现它就会被切错且**不会报错**（只会静默给出
     * 错误路径 + 0 大小）。NUL 是 POSIX 文件名中唯一不可能出现的字节。
     *
     * 容错策略：**跳过**格式不符的项，而不是整体失败。一项坏掉不应让整次扫描落空。
     */
    internal fun parseWalkResponse(payload: String): Map<String, Long> {
        if (payload.isEmpty()) return emptyMap()
        val result = HashMap<String, Long>(payload.length / 48 + 16)
        payload.lineSequence().forEach { line ->
            if (line.isEmpty()) return@forEach
            // 需要 F / 路径 / 大小 三段；目录项（D）在 walk 里不会出现，出现也忽略
            val p = line.split('\u0000')
            if (p.size >= 3 && p[0] == "F") {
                result[p[1]] = p[2].toLongOrNull() ?: 0L
            }
        }
        return result
    }

    /** 回退路径：逐目录遍历（每个目录一次 IPC）。同样返回 size，不再让调用方重复查询。 */
    private suspend fun walkPerDirectory(
        context: Context,
        path: String,
        maxDepth: Int,
    ): Map<String, Long> {
        val results = LinkedHashMap<String, Long>()

        suspend fun walk(
            p: String,
            depth: Int,
        ) {
            if (depth > maxDepth) return
            val entries = listFiles(context, p) ?: return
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
        return results
    }

    /**
     * 将特权文件复制到双方共享目录（外部私有目录，app 与 shell 均可读写）。
     * 注意：不能用 cacheDir（/data/user/0/... 私有目录），shell 进程无写权限。
     * @return 复制后的本地文件，失败返回 null
     */
    suspend fun copyToShared(
        context: Context,
        srcPath: String,
    ): File? {
        val externalDir = context.getExternalFilesDir(null) ?: return null
        val tmpDir = File(externalDir, "tmp").apply { mkdirs() }
        val srcName = srcPath.substringAfterLast('/')
        val dest = File(tmpDir, "embedded_${System.nanoTime()}_$srcName")
        val copied = copyFile(context, srcPath, dest.absolutePath)
        return if (copied > 0 && dest.exists()) {
            dest
        } else {
            dest.delete()
            null
        }
    }

    /**
     * 获取设备序列号（用于 adb -s 指定设备，避免开着模拟器时命令发错设备）。
     * 反射读取 Build.SERIAL；Android 10+ 可能返回 UNKNOWN，届时返回 null。
     */
    @Suppress("DEPRECATION")
    fun getDeviceSerial(): String? =
        try {
            val field = android.os.Build::class.java.getField("SERIAL")
            field.isAccessible = true
            val serial = field.get(null) as? String
            if (!serial.isNullOrBlank() && !serial.equals("unknown", true)) serial else null
        } catch (_: Exception) {
            null
        }

    /**
     * 把 assets 中的 start.sh 复制到应用外部私有目录，供电脑 adb 以 shell 身份执行。
     * 这是 PJM 内置特权服务（FileServerMain）的启动脚本，不依赖 Shizuku。
     * @return 可执行脚本文件；失败返回 null
     */
    fun prepareStartScript(context: Context): File? {
        return try {
            val externalDir = context.getExternalFilesDir(null) ?: return null
            val target = File(externalDir, "start.sh")
            context.assets.open("start.sh").use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
            target.setExecutable(true)
            target
        } catch (e: Exception) {
            PjmLogger.e(TAG, "prepareStartScript failed", e)
            null
        }
    }

    /**
     * adb 启动命令在当前用户下是否可行。
     *
     * 抽出纯逻辑便于单测：UI 只拿得到空串，无法自己区分「外部存储不可用」和
     * 「当前是工作资料」这两种完全不同的失败原因，只能笼统报错。
     *
     * @param isSystemUser 当前进程是否运行在主用户（user 0）下
     * @param hasExternalStorage getExternalFilesDir 是否可用
     */
    internal fun canStartViaAdb(
        isSystemUser: Boolean,
        hasExternalStorage: Boolean,
    ): Boolean = isSystemUser && hasExternalStorage

    /**
     * 当前进程是否运行在主用户（user 0）下。
     *
     * 这条限制是机制性的，不是没做好：adb shell 以 user 0 身份执行，
     * /storage/emulated/10 对 user 0 不允许列目录（Permission denied），
     * 因此工作资料 / 多用户下无论如何都读不到本用户的脚本。
     * 那种场景只能用 Shizuku（运行在同一用户内）。
     */
    fun isPrimaryUser(context: Context): Boolean =
        try {
            (context.getSystemService(Context.USER_SERVICE) as UserManager).isSystemUser
        } catch (_: Exception) {
            true
        }

    /**
     * 生成通过电脑 adb 启动 PJM 内置特权服务的命令。
     * 优先带设备序列号（adb -s <serial>），避免开着模拟器时命令发错设备。
     */
    fun getStartCommand(context: Context): String {
        // 路径必须与 prepareStartScript 实际写入的位置一致：那里写的是
        // getExternalFilesDir(null)/start.sh。硬编码 "/sdcard/..." 在两种情况下一字不差地错：
        //  1. 多用户 / 工作资料（user 10）下真实路径是 /storage/emulated/10/...，adb 执行找不到文件；
        //  2. getExternalFilesDir 返回 null 时旧代码悄悄退化成 files/ 的上一级，指向一个不存在的脚本。
        // 直接用 File 的真实路径，不再自己拼字符串。
        //
        // 工作资料下即使路径正确也没用：adb 以 user 0 执行，
        // /storage/emulated/10 对 user 0 是 Permission denied，读不到本用户的脚本。
        // 这里提前返回空串，让 UI 报「当前用户不可用」而不是让用户拿去执行后失败。
        val scriptFile = prepareStartScript(context)
        val ready = canStartViaAdb(isPrimaryUser(context), hasExternalStorage = scriptFile != null)
        if (!ready || scriptFile == null) return ""
        val scriptPath = scriptFile.absolutePath
        val serial = getDeviceSerial()
        return if (serial != null) {
            "adb -s $serial shell sh $scriptPath"
        } else {
            "adb shell sh $scriptPath"
        }
    }
}
