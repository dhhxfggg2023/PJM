package com.dhhxfggg.pjm.domain.util

import android.content.Context
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * 诊断日志：同时输出到 logcat 与 filesDir/logs 下的两个文件。
 *
 * - W/E 立即落盘并 fsync；I/T 进队列由后台线程批量写；D 只进 logcat
 * - T 用于每 5 秒一条的慢帧统计：和 I 一样批量落盘，但不触发同步 fsync 阻塞渲染线程
 * - E 额外写一份到 error 日志，附内存等上下文快照，便于从用户处取回一线堆栈
 * - 支持 Trace ID，用于串联同一次任务的日志
 */
object PjmLogger {
    private const val LOG_TAG = "PjmLogger"
    private var businessLogFile: File? = null
    private var errorLogFile: File? = null

    // 导出快照所在目录（cacheDir/log_exports）；init 时记录，清日志时一并清掉
    private var exportDir: File? = null

    // W/E 同步写与 pjm-log-writer 异步写会操作同一文件，滚动和追加必须共用一把锁。
    private val diskLock = Any()

    // 异步落盘队列：I 级日志由单独线程批量写入，W/E 仍同步 fsync，保证崩溃前留下记录。
    // 每条日志都 open/write/close 一次文件，会在扫描与导入期间拖慢 IO 与主线程。
    // 队列有界（见 BoundedLogQueue）：写盘跟不上时丢最旧日志，绝不无限涨内存。
    private val pendingLines = BoundedLogQueue()

    @Volatile
    private var writerStarted = false

    @Volatile
    private var crashHandlerInstalled = false

    private val logDateFormatter =
        object : ThreadLocal<SimpleDateFormat>() {
            override fun initialValue(): SimpleDateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        }

    /** 初始化日志目录与后台写线程；应用启动时调用一次 */
    fun init(context: Context) {
        val logDir = File(context.filesDir, "logs").apply { if (!exists()) mkdirs() }
        businessLogFile = File(logDir, "pjm_business.log")
        errorLogFile = File(logDir, "pjm_error.log")
        exportDir = File(context.cacheDir, EXPORT_DIR)
        startLogWriter()

        i(LOG_TAG, "==================== DIAGNOSTIC ENGINE INITIALIZED ====================")
        i(LOG_TAG, "Model: ${android.os.Build.MODEL}, OS: ${android.os.Build.VERSION.RELEASE}, API: ${android.os.Build.VERSION.SDK_INT}")
    }

    /** 生成 8 位 Trace ID，用于串联一次任务流程的日志 */
    fun generateTraceId(): String =
        UUID
            .randomUUID()
            .toString()
            .substring(0, 8)
            .uppercase()

    @Synchronized
    private fun log(
        level: String,
        tag: String,
        msg: String,
        tr: Throwable? = null,
        traceId: String? = null,
    ) {
        val timestamp = logDateFormatter.get()?.format(Date()) ?: "UNKNOWN"
        val threadName = Thread.currentThread().name
        // 防日志注入：tag 与消息体可能含外部可控的文件名，其中的换行会把一条日志拆成多条、
        // 伪造出并不存在的记录。输出与落盘前统一折叠换行。
        val safeTag = tag.replace('\n', ' ').replace('\r', ' ')
        val tId = if (traceId != null) " [${traceId.replace('\n', ' ').replace('\r', ' ')}]" else ""

        val fullMsg = if (tr != null) "${sanitize(msg)}\n${getStackTrace(tr)}" else sanitize(msg)
        val logLine = "[$timestamp] [$level] [$threadName]$tId $safeTag: $fullMsg\n"

        // 1. logcat
        // 本地 JVM 单测中 android.util.Log 是未实现的桩，直接调用会抛 not mocked；
        // 日志失败不得反过来让调用方崩溃。
        runCatching {
            when (level) {
                "D" -> Log.d(safeTag, fullMsg)
                "I", "T" -> Log.i(safeTag, fullMsg)
                "W" -> Log.w(safeTag, fullMsg)
                "E" -> Log.e(safeTag, fullMsg)
            }
        }

        // 2. 持久化：只有 E 级为可靠性阻塞调用线程同步落盘（崩溃处理器走 e()，不能丢）；
        // W/I/T 一律后台批量落盘 —— 批量导入中每个失败条目/警告都会打 W，
        // 若每条都 open/write/fd.sync 一次，去掉逐文件 fsync 后它就成了新的同步 IO 热点。
        when (level) {
            "E" -> writeToDisk(businessLogFile, logLine, isCritical = true)
            "W", "I", "T" -> pendingLines.offer(logLine)
            else -> Unit
        }

        // 3. E 级另写一份到 error 日志，附带上下文快照
        if (level == "E") {
            val contextInfo = captureSystemContext()
            val errorPayload = "--- ERROR CONTEXT SNAPSHOT ---\n$contextInfo\n$logLine\n"
            writeToDisk(errorLogFile, errorPayload, isCritical = true)
        }
    }

    /**
     * 安装全局未捕获异常处理器。
     *
     * 崩溃时先把完整堆栈 fsync 进 error 日志，再交回原有处理器，保留系统默认的崩溃报告与重启行为；
     * 配合「导出诊断日志」，可在崩溃后从用户处取回一线堆栈。
     */
    fun installCrashHandler() {
        // 只在首次安装时包裹默认处理器。以前重复调用会把上一次的 lambda 当作 previous 再包一层；
        // 一旦处理器内部记录日志时自己抛异常，就会沿 previous 链反复调用自己，形成递归并吃满 CPU。
        if (crashHandlerInstalled) return
        crashHandlerInstalled = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                e(
                    "CrashHandler",
                    "UNCAUGHT EXCEPTION on thread [${thread.name}]: ${throwable.javaClass.name}: ${throwable.message}",
                    throwable,
                )
            } catch (_: Throwable) {
                // 记录失败不得影响后续系统处理
            }
            // 交回原有处理器，保留系统默认崩溃行为
            if (previous != null) {
                try {
                    previous.uncaughtException(thread, throwable)
                } catch (_: Throwable) {
                    // 原处理器失败不得再次冒泡到自身
                }
            }
        }
    }

    /**
     * 折叠消息体中的换行与回车，防止外部可控的文件名伪造日志行。
     *
     * 堆栈由 [getStackTrace] 单独生成且本就是多行，因此只清洗调用方传入的 msg。
     */
    private fun sanitize(message: String): String = message.replace('\n', ' ').replace('\r', ' ')

    private fun writeToDisk(
        file: File?,
        content: String,
        isCritical: Boolean,
    ) {
        val target = file ?: return
        synchronized(diskLock) {
            try {
                // 滚动：renameTo 在目标 .old 已存在时会失败，继续追加会让日志无限增长。
                // 这里删掉旧备份并重建，确保任何情况下都能把当前日志压回大小上限内。
                val limit = if (target.name.contains("error")) 20 * 1024 * 1024L else 10 * 1024 * 1024L
                if (target.exists() && target.length() > limit) {
                    val backup = File(target.parent, "${target.name}.old")
                    // 先删过期的 .old 再重试：renameTo 在目标已存在时会失败。
                    // 仍失败时保留当前日志（只让它继续增长），绝不静默删掉历史诊断内容。
                    if (!target.renameTo(backup)) {
                        backup.delete()
                        target.renameTo(backup)
                    }
                }

                FileOutputStream(target, true).use { fos ->
                    fos.write(content.toByteArray(Charsets.UTF_8))
                    if (isCritical) {
                        fos.flush()
                        fos.fd.sync() // 关键日志立即 fsync，进程被杀也能保留
                    }
                }
            } catch (e: Exception) {
                Log.e(LOG_TAG, "Failed to write log to disk: ${e.message}")
            }
        }
    }

    private fun startLogWriter() {
        if (writerStarted) return
        writerStarted = true
        Thread(
            {
                while (true) {
                    try {
                        if (pendingLines.isEmpty()) {
                            Thread.sleep(80)
                            continue
                        }
                        // 取批次与落盘必须在 diskLock 内：clear() 也持同一把锁删文件，
                        // 否则 clear 清完队列后 writer 再用已 poll 出的旧批次重建日志文件。
                        synchronized(diskLock) {
                            val first = pendingLines.poll() ?: return@synchronized
                            val batch = buildLogBatch(first, { pendingLines.poll() }, pendingLines.drainDropped())
                            writeToDisk(businessLogFile, batch, isCritical = false)
                        }
                    } catch (_: InterruptedException) {
                        return@Thread
                    } catch (_: Throwable) {
                        // 写日志失败不得影响主流程
                    }
                }
            },
            "pjm-log-writer",
        ).apply {
            isDaemon = true
            start()
        }
    }

    private fun captureSystemContext(): String {
        val runtime = Runtime.getRuntime()
        val usedMem = (runtime.totalMemory() - runtime.freeMemory()) / 1024 / 1024
        val maxMem = runtime.maxMemory() / 1024 / 1024
        return "Memory: ${usedMem}MB / ${maxMem}MB"
    }

    fun d(
        tag: String,
        msg: String,
        traceId: String? = null,
    ) = log("D", tag, msg, traceId = traceId)

    fun i(
        tag: String,
        msg: String,
        traceId: String? = null,
    ) = log("I", tag, msg, traceId = traceId)

    /**
     * 信息型统计日志：落盘但走异步队列，不触发 fsync。
     * 慢帧统计等高频诊断必须走这里，否则每五秒都会卡住 Choreographer 回调。
     */
    fun infoType(
        tag: String,
        msg: String,
        traceId: String? = null,
    ) = log("T", tag, msg, traceId = traceId)

    fun w(
        tag: String,
        msg: String,
        tr: Throwable? = null,
        traceId: String? = null,
    ) = log("W", tag, msg, tr, traceId)

    fun e(
        tag: String,
        msg: String,
        tr: Throwable? = null,
        traceId: String? = null,
    ) = log("E", tag, msg, tr, traceId)

    /** 带错误码的 E 级日志，错误码会写进消息前缀 */
    fun e(
        tag: String,
        code: Int,
        msg: String,
        tr: Throwable? = null,
        traceId: String? = null,
    ) = log("E", tag, "[Code $code] $msg", tr, traceId)

    private fun getStackTrace(tr: Throwable): String {
        val sw = StringWriter()
        val pw = PrintWriter(sw)
        tr.printStackTrace(pw)
        return sw.toString()
    }

    /** 业务日志文件（导出诊断日志用） */
    fun getLogFile(): File? = businessLogFile

    /** 错误日志文件（导出诊断日志用） */
    fun getErrorLogFile(): File? = errorLogFile

    /**
     * 清空待写队列并删除日志文件与滚动备份。
     *
     * @return 实际删掉的字节数；删不掉的条目保留原样并计入 failedNames，调用方据此如实提示。
     */
    fun clear(): ClearResult =
        synchronized(diskLock) {
            // 与 writer 的「poll 批次 → 写入」共用一把锁：否则 writer 可能已经
            // poll 出旧批次，等 clear 删完文件后又把这批旧日志写回来。
            pendingLines.clear()
            val dir = businessLogFile?.parentFile
            // 用有序集合去重：同一文件可能同时被「当前日志」与「目录枚举」两条路径看到；
            // 重复处理会把已经删掉的文件误计成删除失败。
            val targets = LinkedHashSet<File>()
            businessLogFile?.takeIf { it.exists() }?.let(targets::add)
            errorLogFile?.takeIf { it.exists() }?.let(targets::add)
            // 滚动备份（*.old）以及旧版本/其它模块留在 logs 下的文件一并清掉；
            // 只认普通文件与已知导出目录，不认识的子目录不动（不是日志）。
            dir?.listFiles()?.forEach { f ->
                if (f.isFile || f.name == EXPORT_DIR) targets.add(f)
            }
            // 导出快照写在 cacheDir/log_exports，同样属于日志产物：留在那里会让「清除日志」后
            // 旧日志仍可被分享、占用也不归零。
            exportDir?.takeIf { it.exists() }?.let(targets::add)
            var freed = 0L
            val failed = mutableListOf<String>()
            for (target in targets) {
                val before = sizeOf(target)
                val removed = runCatching { target.deleteRecursively() }.getOrElse { false }
                if (removed && !target.exists()) {
                    freed += before
                } else {
                    failed += target.name
                }
            }
            ClearResult(freedBytes = freed, failedNames = failed)
        }

    private fun sizeOf(file: File): Long =
        when {
            !file.exists() -> 0L
            file.isFile -> file.length()
            else -> file.listFiles()?.sumOf(::sizeOf) ?: 0L
        }

    /** 清理日志的结果：释放的字节数与删除失败的条目名 */
    data class ClearResult(
        val freedBytes: Long,
        val failedNames: List<String>,
    )

    /**
     * 生成一份可分享的诊断日志副本（业务日志 + 错误日志各一份，都在同一次加锁内快照）。
     *
     * 为什么不直接把两个原文件交给分享面板：
     * - 原文件随后可能被滚动（rename 成 .old）或清空，接收方读到半截；
     * - 原日志在 filesDir/logs 下，外部应用只能通过 FileProvider 临时拿读权限；
     * - 错误日志（E 级堆栈与崩溃上下文）过去从未被导出，只导出业务日志会漏掉排查闪退的关键信息。
     *
     * 副本写到 cacheDir/log_exports（已在 file_paths.xml 中声明），与 ai_exports 一样留 24 小时 TTL，
     * 由 [clear] 的共享目录规则回收。
     *
     * @return 实际存在的副本文件列表（可能 0 个）；导出目录写不进去时返回空列表
     */
    fun exportSnapshot(
        context: Context,
        now: Long = System.currentTimeMillis(),
    ): List<File> {
        val outDir = File(context.cacheDir, EXPORT_DIR)
        exportDir = outDir
        if (!runCatching { outDir.mkdirs() || outDir.isDirectory }.getOrDefault(false)) return emptyList()
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmssSSS", Locale.US).format(Date(now))
        val exported = mutableListOf<File>()
        synchronized(diskLock) {
            for ((source, prefix) in listOf(businessLogFile to "pjm_business", errorLogFile to "pjm_error")) {
                val file = source ?: continue
                if (!file.isFile || file.length() == 0L) continue
                val target = uniqueTarget(outDir, "$prefix-$stamp")
                val ok =
                    runCatching {
                        file.inputStream().use { input -> target.outputStream().use { output -> input.copyTo(output) } }
                    }.isSuccess
                if (ok && target.length() > 0L) exported += target else target.delete()
            }
        }
        return exported.distinct()
    }

    /** 同一毫秒内并发/重复导出不能互相覆盖：已有同名文件时依次尝试 -2、-3…… */
    private fun uniqueTarget(
        outDir: File,
        baseName: String,
    ): File {
        var target = File(outDir, "$baseName.log")
        var n = 2
        while (target.exists()) {
            target = File(outDir, "$baseName-$n.log")
            n++
        }
        return target
    }

    private const val EXPORT_DIR = "log_exports"
}
