package com.dhhxfggg.pjm.domain.util

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.system.Os
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.db.FileDao
import com.dhhxfggg.pjm.data.model.FileEntity
import kotlinx.coroutines.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.*
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.*
import java.util.concurrent.Executors

/** 一次操作的结果回执，由界面层消费后做提示 */
sealed class OperationResult {
    data class Success(
        val action: String,
        val uris: List<Uri>,
        val imported: Int = 0,
        val skipped: Int = 0,
        val failed: Int = 0,
        val volumes: Int = 0,
    ) : OperationResult()

    data class Error(
        val action: String,
        val message: String,
    ) : OperationResult()

    data class PasswordRequired(
        val fileName: String,
        val uris: List<Uri>,
    ) : OperationResult()

    /**
     * 本次解压没有让用户输密码，而是自动套用了「以前保存过的密码」。
     *
     * 必须上报给界面：不提示的话用户看到加密包自己解开了，会误以为文件本来就没加密，
     * 从而对文件的实际保护状态产生错误判断。
     *
     * @param fileName 压缩包名
     * @param passwordLength 命中的密码长度（只给长度，不暴露密码本身）
     */
    data class AutoPasswordUsed(
        val fileName: String,
        val passwordLength: Int,
    ) : OperationResult()
}

/** 导入操作的统计结果，用于完成后的汇总反馈 */
data class IngestionSummary(
    val imported: Int = 0,
    val skipped: Int = 0,
    val failed: Int = 0,
    /** 真正以普通文件入库、可询问是否删除原件的源 uri。
     *  pjm 加密容器只解密不落库，不进入该列表，也不参与删除询问。 */
    val deletableUris: List<Uri> = emptyList(),
)

/**
 * 资源柜门面：对外保留统一入口，纯逻辑下沉到 [CabinetPaths]、[CabinetNaming]、[CabinetTasks] 等对象。
 *
 * 磁盘搬运与索引写入集中在这里，调用方只依赖本对象的公开方法。
 */

object CabinetManager {
    private const val TAG = "CabinetManager"
    private const val CABINET_ROOT = CabinetPaths.CABINET_ROOT

    /** 临时文件清理时间窗：只清理 1 小时前的残留，避免误删正在写入的容器 */
    private const val STALE_TEMP_MIN_AGE_MS = 60L * 60 * 1000
    private val mutex = Mutex()

    /**
     * 数据库写入互斥。
     *
     * 全量同步按分类整体替换（先删该分类再插入），与导入、打包的 upsert 并发时，
     * 「删除到插入」之间的窗口会把刚入库的行删掉：文件仍在磁盘，界面上却暂时看不到。
     * 因此所有写入串行执行，代价可忽略。
     */
    internal val dbWriteMutex = Mutex()

    internal suspend fun <T> withDbWriteLock(block: suspend () -> T): T = dbWriteMutex.withLock { block() }

    /**
     * 资源柜「发布」锁：先拿目录互斥（与全量重建、删除、迁移同一把），再拿数据库写锁。
     *
     * 锁序固定为 mutex → dbWriteMutex，与 deleteFile / fullSyncDatabase / 迁移一致。
     * 增量入库的「文件落正式路径 → 写索引」必须在同一把锁内完成，否则全量重建
     * 在列举目录之后、替换分类之前会把刚入库的行覆盖掉。
     */
    internal suspend fun <T> withPublishLock(block: suspend () -> T): T = mutex.withLock { dbWriteMutex.withLock { block() } }

    object PjmDispatchers {
        val IO = Executors.newFixedThreadPool(8).asCoroutineDispatcher()

        // 加密线程池设上限：避免核数很多时线程全开，控制功耗与锁竞争
        val Crypto =
            Executors
                .newFixedThreadPool(
                    Runtime.getRuntime().availableProcessors().coerceIn(2, 8),
                ).asCoroutineDispatcher()
        val Database = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

        /**
         * 图片与媒体解码专用调度器，固定 3 路并发。
         *
         * 解码同时吃 CPU 与内存（一张大图解码后即数十 MB 堆），与哈希、复制这类普通 IO
         * 混在同一个线程池会同时打满 CPU 与堆（OOM 的来源），并挤占删除、导入等用户可感知的操作。
         * 固定 3 路即可，且不占用 IO 池线程。
         */
        @OptIn(ExperimentalCoroutinesApi::class)
        val Decode = Dispatchers.Default.limitedParallelism(3)
    }

    const val ADAPTIVE_BUFFER_SIZE = 1024 * 1024
    val MAX_PARALLEL_TASKS = if (Runtime.getRuntime().availableProcessors() >= 8) 4 else 2

    private val byteArrayPool = Collections.synchronizedList(LinkedList<ByteArray>())

    fun acquireBuffer(): ByteArray =
        synchronized(byteArrayPool) {
            if (byteArrayPool.isEmpty()) ByteArray(ADAPTIVE_BUFFER_SIZE) else byteArrayPool.removeAt(0)
        }

    /**
     * 归还 1MB 缓冲。
     *
     * 默认不清零：digest、copy、hash 都是高频路径，每块 1MB 的 Arrays.fill 会白费大量内存带宽。
     * 只有容器与密码相关的缓冲需要擦除，由调用方传 [secure] = true。
     */
    fun releaseBuffer(
        buffer: ByteArray,
        secure: Boolean = false,
    ) {
        if (secure) Arrays.fill(buffer, 0.toByte())
        synchronized(byteArrayPool) { if (byteArrayPool.size < 16) byteArrayPool.add(buffer) }
    }

    // 分类常量转发到 CabinetCategories：门面签名不变，取值统一在那里维护
    const val CAT_PJM = CabinetCategories.CAT_PJM
    const val CAT_BILI_VIDEOS = CabinetCategories.CAT_BILI_VIDEOS
    const val CAT_IMAGES = CabinetCategories.CAT_IMAGES
    const val CAT_VIDEOS = CabinetCategories.CAT_VIDEOS
    const val CAT_AUDIOS = CabinetCategories.CAT_AUDIOS
    const val CAT_TEXTS = CabinetCategories.CAT_TEXTS
    const val CAT_OTHERS = CabinetCategories.CAT_OTHERS
    val CATEGORIES = CabinetCategories.CATEGORIES

    // ===== 并发进度与全局信号：转发到 CabinetTasks，外部调用点不变 =====
    const val TASK_DEFAULT = CabinetTasks.TASK_DEFAULT
    const val TASK_DELETE = CabinetTasks.TASK_DELETE
    const val TASK_DUPLICATES = CabinetTasks.TASK_DUPLICATES
    const val TASK_SYNC = CabinetTasks.TASK_SYNC
    const val TASK_STORE = CabinetTasks.TASK_STORE
    const val TASK_ENCRYPT = CabinetTasks.TASK_ENCRYPT
    const val TASK_EXTRACT = CabinetTasks.TASK_EXTRACT
    const val TASK_BILI_SCAN = CabinetTasks.TASK_BILI_SCAN
    const val TASK_BILI_SCAN_MERGED = CabinetTasks.TASK_BILI_SCAN_MERGED
    const val TASK_BILI_IMPORT = CabinetTasks.TASK_BILI_IMPORT
    const val TASK_BILI_IMPORT_MERGED = CabinetTasks.TASK_BILI_IMPORT_MERGED
    const val TASK_INTEGRITY = CabinetTasks.TASK_INTEGRITY
    const val TASK_CLEAR_CACHE = CabinetTasks.TASK_CLEAR_CACHE
    const val TASK_CLEAR_LOGS = CabinetTasks.TASK_CLEAR_LOGS
    const val TASK_RESET = CabinetTasks.TASK_RESET
    const val TASK_RECOVER = CabinetTasks.TASK_RECOVER
    const val TASK_INIT = CabinetTasks.TASK_INIT

    val operationResults = CabinetTasks.operationResults
    val refreshSignal = CabinetTasks.refreshSignal
    val activeTasks = CabinetTasks.activeTasks
    val isOperationActive: Boolean get() = CabinetTasks.isOperationActive

    fun requestCancelTask(taskId: String) = CabinetTasks.requestCancelTask(taskId)

    /**
     * 登记任务的协程，让「取消」按钮能真正中断它。
     *
     * 长任务在协程体开头调用一次即可（见 [CabinetTasks.registerTaskJob]）。
     */
    fun registerTaskJob(
        taskId: String,
        job: kotlinx.coroutines.Job?,
    ) = CabinetTasks.registerTaskJob(taskId, job)

    fun isTaskCancelled(taskId: String): Boolean = CabinetTasks.isTaskCancelled(taskId)

    fun tryBeginOperation(taskId: String = "default"): Boolean = CabinetTasks.tryBeginOperation(taskId)

    fun endOperation(taskId: String = "default") = CabinetTasks.endOperation(taskId)

    fun updateProgress(
        progress: Float,
        message: String,
        taskId: String = "default",
        isActive: Boolean = true,
        isError: Boolean = false,
        isIndeterminate: Boolean = false,
        stages: List<Float>? = null,
    ) = CabinetTasks.updateProgress(progress, message, taskId, isActive, isError, isIndeterminate, stages)

    fun clearProgress(taskId: String = "default") = CabinetTasks.clearProgress(taskId)

    fun triggerRefresh() = CabinetTasks.triggerRefresh()

    fun notifyResult(result: OperationResult) = CabinetTasks.notifyResult(result)

    /**
     * 检查剩余空间：需覆盖 [requiredSize] 并额外预留 100MB。
     *
     * 空间不足时**抛 IOException**（不返回 PjmResult）：
     * 这个检查在写盘**之前**做，是一整个文件写入动作的前置条件，
     * 而写盘路径（digestFileToEntity）本身就把 IOException 收敛成 PjmResult.Failure。
     * 若这里改成返回 Failure，调用方必须同时处理「返回值」与「抛异常」两条路径，
     * 很容易只处理一条而漏掉空间不足这个最常见的失败原因（#34）。
     */
    fun ensureDiskSpace(
        context: Context,
        requiredSize: Long = 0,
    ) {
        val usable = context.filesDir.usableSpace
        // usableSpace == 0 意味着「平台报不出可用空间」
        // （部分 ROM 的私有目录、SAF 挂载点、JVM 测试环境都这样），
        // 不能当成「空间为零」而拒绝一切写入 —— 那会让所有写入路径直接失败。
        // 宁可放过预检（真写满时仍会 ENOSPC 报错），也不能把应用锁死。
        if (usable <= 0L) return
        if (usable < (requiredSize + 100 * 1024 * 1024L)) {
            throw IOException(context.getString(R.string.error_insufficient_storage_extract))
        }
    }

    /**
     * 把输入流写入资源柜并生成索引实体。
     *
     * 先写 cacheDir 下的临时文件再 rename，失败路径会清理临时文件与已落盘的半截目标，
     * 保证磁盘上不出现「不在数据库里的孤儿文件」。
     *
     * ### 为什么入库时就顺手算 MD5
     * 只在「从电脑取回」那一条异步路径补算指纹是不够的：入库若一律写 `contentHash = null`，
     * 就会**每次入库都新建一个没有指纹的文件**，完整性校验永远把它们报成
     * 「未参与校验」，用户看到的问题数量只会随使用不断增长，而补建指纹的动作
     * 又因为「视频不算」的规则永远收敛不了。
     *
     * 入库时数据本来就在手上（刚写下去的字节），单遍流式算 MD5 边写边摘要，
     * 不需要再读一遍磁盘。失败（IO 异常等）只留 null，不影响入库本身 ——
     * 指纹是「可以后补」的属性，不能因为算不出指纹就拒收文件。
     */
    suspend fun digestFileToEntity(
        context: Context,
        fileName: String,
        inputStream: InputStream,
        expectedSize: Long = 0L,
        overrideCategory: String? = null,
    ): PjmResult<FileEntity> =
        withContext(PjmDispatchers.IO) {
            // 名字不可信时按内容识别真实类型：无后缀/错后缀的图片（聊天软件转存、
            // 网页另存、手动改名）只看扩展名会一律落进「其他」，图片打不开、视频不能播。
            //
            // **放在这里而不是各个调用方**：本函数是「名字 → 实体」的唯一出口，
            // 分享导入、压缩包条目、容器提取、传输接收全都经过它；
            // 在调用方各补一份必然漂移（此前就是这么漏掉容器提取那条路径的）。
            val resolvedName =
                if (FileTypeSniffer.needsSniff(fileName)) {
                    sniffName(inputStream, fileName)
                } else {
                    fileName
                }
            val category = overrideCategory ?: FileUtils.getCategory(resolvedName)
            // 命名与入库时间共用同一个时间戳，图片的物理名与显示名都由它派生
            val importedAt = System.currentTimeMillis()
            val targetFile = getNextCabinetPath(context, category, resolvedName, importedAt)
            val tempFile = File(context.cacheDir, "digest_${UUID.randomUUID()}.tmp")
            // 已知大小必须先查空间：入库直接写盘，超大分享文件或恶意 .pjm 条目会把 filesDir 写满
            if (expectedSize > 0) ensureDiskSpace(context, expectedSize)
            // 边写边算的 MD5：数据经过一次就不再回读
            val digest = MessageDigest.getInstance("MD5")
            try {
                FileOutputStream(tempFile).use { fos ->
                    if (expectedSize > 0) {
                        try {
                            Os.posix_fallocate(fos.fd, 0, expectedSize)
                        } catch (_: Exception) {
                        }
                    }
                    if (inputStream is FileInputStream) {
                        // FileChannel.transferTo 不保证一次传完，可能只传一部分就返回。
                        // 必须循环传输并校验总长度：只调一次会把短传后的长度当作真实内容固化，
                        // GB 级合并视频会静默损坏。任何短传都抛异常走失败回滚。
                        // transferTo 走内核零拷贝，不经过用户态缓冲，没法同时喂给摘要器 ——
                        // 这条路改成普通的读-写循环，代价是多一次内核往返，换来入库即有指纹。
                        val srcChannel = inputStream.channel
                        val srcSize = srcChannel.size()
                        // 复用全局 1MB 缓冲池，而不是每次 allocate 一个新的
                        val raw = acquireBuffer()
                        val buffer = ByteBuffer.wrap(raw)
                        try {
                            var pos = 0L
                            while (pos < srcSize) {
                                buffer.clear()
                                val n = srcChannel.read(buffer, pos)
                                if (n <= 0) throw IOException("channel read stalled at " + pos + " / " + srcSize)
                                digest.update(raw, 0, n)
                                fos.write(raw, 0, n)
                                pos += n
                            }
                            if (pos != srcSize) throw IOException("short write: " + pos + " / " + srcSize)
                        } finally {
                            releaseBuffer(raw)
                        }
                    } else {
                        val buffer = acquireBuffer()
                        try {
                            var n: Int
                            var writtenTotal = 0L
                            var nextDiskCheck = 16L * 1024 * 1024
                            while (inputStream.read(buffer).also { n = it } != -1) {
                                digest.update(buffer, 0, n)
                                fos.write(buffer, 0, n)
                                writtenTotal += n
                                // 长度未知的流（ZIP 条目、分享 URI）边写边查剩余空间：
                                // 恶意或异常数据写满 filesDir 会引发系统级故障
                                if (writtenTotal >= nextDiskCheck) {
                                    nextDiskCheck += 16L * 1024 * 1024
                                    if (context.filesDir.usableSpace < 64L * 1024 * 1024) {
                                        throw IOException("Not enough storage while ingesting " + fileName)
                                    }
                                }
                            }
                        } finally {
                            releaseBuffer(buffer)
                        }
                    }
                    // posix_fallocate 会先把长度撑到 expectedSize。实际写入更少时
                    // （源流偏短，或 MediaStore 报的 SIZE 已过期），尾部会留下大段 0，
                    // 索引的 size 也会按撑大的长度记录，产出长度对得上但尾部全零的损坏文件。
                    // 因此按实际写入量截断，保证 length() 与内容一致。
                    val written = fos.channel.position()
                    if (expectedSize > 0 && written < expectedSize) {
                        fos.channel.truncate(written)
                    }
                    fos.channel.force(true)
                }
                // 正式路径的发布（rename/回退复制）必须与全量重建的目录列举互斥：
                // 调用方若已持有 withPublishLock，就只做发布；否则在这里短暂持有发布锁。
                val publish: suspend () -> Unit = {
                    if (!tempFile.renameTo(targetFile)) {
                        // 回退复制必须用 use{} 包裹并显式 flush 与 fsync：内联创建且不关闭的输出流
                        // 每次走到这里都会泄漏一个 fd，耗尽后整个入库流程失败
                        FileOutputStream(targetFile).use { out ->
                            tempFile.inputStream().use { input -> input.copyTo(out) }
                            out.flush()
                            out.fd.sync()
                        }
                        tempFile.delete()
                    }
                }
                withPublishLock { publish() }

                // 不要调用 MediaScannerConnection.scanFile：资源柜在应用私有目录，媒体库不会收录，
                // 每次回调都是 uri=null，每个文件白付一次跨进程扫描

                // 音频入库即按标签标题命名：等到首次打开播放器才显示正确名字，
                // 列表里就一直是「一串数字.mp3」，用户根本认不出是哪个文件。
                // 标签读不出来时 AudioLabeler 会原样返回文件名。
                val displayName =
                    if (category == CabinetCategories.CAT_AUDIOS) {
                        AudioLabeler.resolve(
                            rawName = resolvedName,
                            title = AudioLabeler.readTitle(targetFile),
                            extension = FileUtils.getFileExtension(resolvedName),
                            isMachineName = { FileUtils.isMachineNameText(it) },
                        )
                    } else {
                        resolvedName
                    }

                PjmResult.Success(
                    FileEntity(
                        relativePath = getRelativePath(context, targetFile),
                        name = displayName,
                        size = targetFile.length(),
                        category = category,
                        // lastModified 只有一个主人：磁盘上这个文件的真实 mtime。
                        // 入库时间由 importedAt 单独记（下面一行），两列语义不能混：
                        // 混了之后全量同步路径（写的是真实 mtime）与入库路径写的不是同一个含义，
                        // 重建索引时该列整体漂移，CacheKeys 派生的缩略图 / 感知指纹缓存键全部作废，
                        // 孤儿清扫把旧缓存删光，于是每次重建索引都要把全库缩略图与指纹重算一遍。
                        lastModified = targetFile.lastModified(),
                        isImage = FileUtils.isImageFile(resolvedName),
                        extension = FileUtils.getFileExtension(resolvedName),
                        // 入库即有指纹：data 刚流过一次，摘要已经算好（见上面 digest 的说明）。
                        // 失败路径（异常中断、或指纹列仍为空的历史行）仍可能为 null，
                        // 由后台的指纹补齐与设置页的「补建指纹」兜底。
                        contentHash = runCatching { CabinetScanner.toHex(digest.digest()) }.getOrNull(),
                        importedAt = importedAt,
                        // 入库日与入库时间同源写入：热力图只读这一列，漏写会让新文件掉进 1970 分组
                        importedDay = FileEntity.importedDayOf(importedAt, importedAt),
                    ),
                )
            } catch (e: Exception) {
                tempFile.delete()
                // 回退复制中途失败时半截 targetFile 会留在资源柜，下次全量同步会把它当正常文件索引，
                // 形成占空间、可被分享的幽灵条目
                runCatching { if (targetFile.exists()) shredFile(targetFile) }
                PjmResult.Failure("Ingest failed", exception = e)
            } finally {
                // 输入流由本函数负责关闭：调用方传入的 contentResolver 流与合并临时文件流
                // 若都不关闭，批量导入上百个视频后 fd 会耗尽。close 幂等，调用方再关一次无害。
                runCatching { inputStream.close() }
            }
        }

    fun getCategoryDir(
        context: Context,
        category: String,
    ): File = CabinetPaths.getCategoryDir(context, category)

    fun getFileFromEntity(
        context: Context,
        entity: FileEntity,
    ): File = CabinetPaths.getFileFromEntity(context, entity)

    fun getRelativePath(
        context: Context,
        file: File,
    ): String = CabinetPaths.getRelativePath(context, file)

    /** 判断是否为容器写入过程中的临时文件：不索引、不参与迁移 */
    internal fun isTransientFile(file: File): Boolean = file.name.contains(CryptoUtils.TEMP_FILE_MARKER)

    /**
     * 冷启动清理的时间窗：只删 1 小时前的残留。
     *
     * 只按文件名判断会与正在进行的导出并发：导出刚建好 .tmp_ 容器尚未写完，清理就把它删掉，
     * 导出随即失败且没有任何提示。真正的崩溃残留必然早于 1 小时。
     */
    private fun isStaleTemp(file: File): Boolean = System.currentTimeMillis() - file.lastModified() > STALE_TEMP_MIN_AGE_MS

    /**
     * 冷启动清理：删除崩溃或被系统杀死时残留的容器临时文件。
     *
     * 这些文件正常会在 rename 成功或异常分支中删除，只有进程异常终止才会留下；
     * 它们占空间、会被误索引，内容也多为不完整容器，没有保留价值。
     *
     * @return 实际清理的数量
     */
    suspend fun cleanupStaleTempFiles(context: Context): Int =
        withContext(PjmDispatchers.IO) {
            var removed = 0
            CATEGORIES.forEach { cat ->
                getCategoryDir(context, cat).listFiles()?.forEach { f ->
                    if (f.isFile && isTransientFile(f) && isStaleTemp(f) && shredFile(f)) removed++
                }
            }
            // 特权文件服务与 Shizuku 会把解密后的音视频复制到 getExternalFilesDir/tmp 供 shell 读取，
            // 这些副本不在资源柜内，也没有其他清理路径。同样套用时间窗：
            // 它们可能正被播放或导出任务读取，过新的不动。
            context.getExternalFilesDir(null)?.let { ext ->
                File(ext, "tmp").listFiles()?.forEach { f ->
                    if (f.isFile && (f.name.startsWith("embedded_") || f.name.startsWith("shizuku_")) && isStaleTemp(f)) {
                        if (shredFile(f)) removed++
                    }
                }
            }
            if (removed > 0) PjmLogger.i(TAG, "已清理 $removed 个残留临时文件")
            removed
        }

    fun getNextCabinetPath(
        context: Context,
        category: String,
        originalName: String,
        importedAt: Long = System.currentTimeMillis(),
    ): File = CabinetPaths.getNextCabinetPath(context, category, originalName, importedAt)

    /**
     * 名字不可信时按内容识别真实类型，返回应当使用的文件名。
     *
     * 无后缀/错后缀的文件（聊天软件转存、网页另存、手动改名）光看扩展名会一律
     * 落进「其他」分类，图片打不开、视频不能播。这里读头部若干字节判断真实类型。
     *
     * 流有三种情况，都要能正确回退到起点 —— 后面的写入必须拿到**完整**内容：
     * 1. 支持 mark/reset：mark 后读，再 reset；
     * 2. `FileInputStream`：不支持 mark，但可以记下 channel 位置、读完后 seek 回去；
     * 3. 都不行：**不嗅探**。宁可让它留在「其他」，也不能消费掉头部导致文件损坏。
     */
    private fun sniffName(
        inputStream: InputStream,
        fileName: String,
    ): String {
        val head =
            when {
                inputStream.markSupported() ->
                    runCatching {
                        inputStream.mark(FileTypeSniffer.HEAD_SIZE)
                        FileTypeSniffer.readHead(inputStream).also { inputStream.reset() }
                    }.getOrNull()
                inputStream is FileInputStream ->
                    runCatching {
                        val start = inputStream.channel.position()
                        FileTypeSniffer
                            .readHead(inputStream)
                            .also { inputStream.channel.position(start) }
                    }.getOrNull()
                else -> null
            }
        val sniffed = head?.let { FileTypeSniffer.sniff(it, it.size) } ?: return fileName
        // 必须改写后缀：分类、isImage 与各查看器的分流全部由后缀派生。
        // 不改的话文件照样进「其他」，点开仍是空的 —— 嗅探就白做了。
        val newName = FileTypeSniffer.applyExtension(fileName, sniffed.extension)
        if (newName != fileName) PjmLogger.i(TAG, "按内容识别类型: $fileName -> $newName")
        return newName
    }

    suspend fun extractPjmToCabinet(
        context: Context,
        entity: FileEntity,
        fileDao: FileDao,
    ) = withContext(PjmDispatchers.IO) {
        val file = getFileFromEntity(context, entity)
        // 提取过程必须有可见反馈：否则点击「立即提取」后静默执行，成功与失败都无从感知
        updateProgress(0.1f, context.getString(R.string.status_extracting, entity.name), taskId = TASK_EXTRACT)
        var count = 0
        var failed = false
        // 单条目失败计数。只挂 onSuccess 是不够的：落盘失败的条目既不计入 count、也不记日志、
        // 也不通知用户：一个含 10 个条目的容器，若 3 个因空间不足/IO 错误写入失败，
        // 界面仍显示「已成功提取 7 个」，用户以为内容完整 —— 而那 3 个条目
        // 的源数据早已随容器一起不可见，等于静默丢文件。
        var failedEntries = 0
        var lastEntryError: String? = null
        try {
            CryptoUtils.decryptPjmToEntries(context, listOf(Uri.fromFile(file))) { name, input ->
                digestFileToEntity(context, name, input)
                    .onFailure { failure ->
                        failedEntries++
                        lastEntryError = failure.message
                        PjmLogger.e(TAG, "容器条目入库失败: " + name + " -> " + failure.message)
                    }.onSuccess {
                        try {
                            fileDao.upsertLocked(it)
                            count++
                            CabinetManager.updateProgress(
                                0.1f + 0.8f * (count / 100f).coerceAtMost(1f),
                                context.getString(R.string.status_extracting, entity.name),
                                taskId = TASK_EXTRACT,
                            )
                        } catch (e: Exception) {
                            // 写库失败时刚生成的明文文件没有索引行，必须清掉，否则成为永久孤儿。
                            runCatching { shredFile(getFileFromEntity(context, it)) }
                            failedEntries++
                            lastEntryError = e.message ?: e.javaClass.simpleName
                            PjmLogger.e(TAG, "容器条目写库失败，已清理副本: " + name, e)
                        }
                    }
            }
        } catch (e: Exception) {
            failed = true
            PjmLogger.e(TAG, "Extract failed for ${entity.name}", e)
        }
        if (failed || count == 0) {
            updateProgress(0f, context.getString(R.string.error_extract_failed, entity.name), taskId = TASK_EXTRACT, isError = true)
        } else if (failedEntries > 0) {
            // 部分条目失败绝不能报「提取完成」：用户必须知道有几个没进来。
            updateProgress(
                1f,
                context.getString(R.string.status_extract_partial, count, failedEntries),
                taskId = TASK_EXTRACT,
                isError = true,
            )
            PjmLogger.w(TAG, "容器部分条目未入库: " + count + " 成功 / " + failedEntries + " 失败，最后错误: " + lastEntryError)
        } else {
            updateProgress(1f, context.getString(R.string.status_extract_complete, count), taskId = TASK_EXTRACT)
        }
        delay(1500)
        clearProgress(TASK_EXTRACT)
        CabinetManager.triggerRefresh()
    }

    suspend fun deleteFile(
        context: Context,
        relativePath: String,
        fileDao: FileDao,
    ) = withContext(PjmDispatchers.IO) {
        mutex.withLock {
            // 顺序固定为「先删物理文件，成功后再删缓存与索引」：
            // 先删数据库行时，物理删除失败的明文会永久留在 pjm_vault，且不再被任何界面或扫描看到
            val target = File(File(context.filesDir, CABINET_ROOT), relativePath)
            if (!shredFile(target)) {
                notifyDeleteFailure(context, 1)
                return@withLock
            }
            try {
                fileDao.findByRelativePath(relativePath)?.let {
                    ThumbnailCache.delete(context, it)
                    ImageFingerprintCache.delete(context, it)
                }
            } catch (e: Exception) {
                // 缓存删除失败不影响文件已删除的事实，但必须留痕，否则只能看到空间对不上
                PjmLogger.w(TAG, "清理缩略图/指纹失败: $relativePath", e)
            }
            // 数据库变更必须与写入路径共用同一把锁：只拿 mutex 时，导入、打包与查重回写走的
            // dbWriteMutex 与之互不排斥，查重那批「删除前算出的 upsert」会把刚删掉的行插回去，
            // 产生「有行、无文件」的幽灵条目
            withDbWriteLock { fileDao.deleteByRelativePath(relativePath) }
            triggerRefresh()
        }
    }

    suspend fun deleteFiles(
        context: Context,
        relativePaths: List<String>,
        fileDao: FileDao,
    ) = withContext(PjmDispatchers.IO) {
        if (relativePaths.isEmpty()) return@withContext
        mutex.withLock {
            val root = File(context.filesDir, CABINET_ROOT)
            val failedPaths = mutableListOf<String>()
            relativePaths.forEach { relPath ->
                // 同 deleteFile：物理删除失败的文件保留索引与缓存，
                // 避免界面已删除、明文仍在磁盘的隐私问题与空间泄漏
                if (!shredFile(File(root, relPath))) {
                    PjmLogger.e(TAG, "物理删除失败，保留索引: $relPath")
                    failedPaths.add(relPath)
                    return@forEach
                }
                try {
                    fileDao.findByRelativePath(relPath)?.let {
                        ThumbnailCache.delete(context, it)
                        ImageFingerprintCache.delete(context, it)
                    }
                } catch (e: Exception) {
                    PjmLogger.w(TAG, "清理缩略图/指纹失败: $relPath", e)
                }
            }
            val deletedPaths = relativePaths - failedPaths.toSet()
            if (deletedPaths.isNotEmpty()) withDbWriteLock { fileDao.deleteByRelativePaths(deletedPaths) }
            if (failedPaths.isNotEmpty()) notifyDeleteFailure(context, failedPaths.size)
            triggerRefresh()
        }
    }

    /**
     * 物理删除失败的用户可见反馈。
     *
     * 不能抛异常：调用方都在 viewModelScope 中直接 await，抛出去会成为未捕获异常导致崩溃。
     * 也不能静默：否则用户以为文件已删除，明文其实仍在磁盘上。
     * 这里走应用内提示条，数据库行保持不变，用户可重试。
     */
    private fun notifyDeleteFailure(
        context: Context,
        failedCount: Int,
    ) {
        PjmLogger.e(TAG, "物理删除失败 $failedCount 个，已保留索引以便重试")
        AppNoticeBus.warning(title = context.getString(R.string.toast_delete_failed, failedCount))
    }

    /**
     * 删除文件，直接物理删除而不再覆写。
     *
     * 闪存介质上覆写无法真正抹除数据，却让 GB 级文件的删除耗时以分钟计，
     * 进度长时间停在中间。
     *
     * @return 调用结束后文件是否确实不存在。返回值必须如实反映删除结果：
     *   调用方据此决定是否删除索引，否则明文会永久残留在 pjm_vault 中，
     *   用户以为已删除却再也找不到，既违背隐私承诺也无法回收空间。
     */
    internal fun shredFile(file: File): Boolean {
        if (!file.exists()) return true
        return try {
            file.delete() || !file.exists()
        } catch (_: Exception) {
            !file.exists()
        }
    }

    suspend fun fullSyncDatabase(
        context: Context,
        fileDao: FileDao,
        onProgress: (Float) -> Unit = {},
    ) = withContext(PjmDispatchers.IO) {
        mutex.withLock {
            // 按分类收集文件，后续逐分类取旧行、逐分类生成实体，
            // 避免一次性把全库旧行读进内存
            val filesByCategory = LinkedHashMap<String, MutableList<File>>()
            // 跳过容器写入残留的临时文件（`*.tmp_*`）：它们与正式容器同目录，进程被杀时不会被清理，
            // 而 getFileExtension 会把 `X.pjm.1.tmp_123` 判成 "pjm"，半成品容器就会被当成正式资产索引
            var listingFailed = false
            CATEGORIES.forEach { cat ->
                val files = getCategoryDir(context, cat).listFiles()
                if (files == null) {
                    // listFiles() 返回 null 表示目录不可读或 IO 失败，不能当成空目录处理
                    listingFailed = true
                    return@forEach
                }
                // 列举成功的空目录也要进 map：该分类会被替换成 0 行，清掉已不存在文件的残留索引；
                // 列举失败而未进入 map 的分类则完全不动
                val categoryFiles = filesByCategory.getOrPut(cat) { mutableListOf() }
                files.filter { it.isFile && !isTransientFile(it) }.forEach { f -> categoryFiles.add(f) }
            }
            val totalCount = filesByCategory.values.sumOf { it.size }

            // 重建索引时必须保留未变化文件的 contentHash：整体替换会把 MD5 与视频感知指纹抹掉，
            // 下次查重就要把整个库（可能几十 GB）重新读一遍，为清掉一两条幽灵记录付出十几分钟重算。
            //
            // 沿用条件：relativePath 相同且 size、lastModified 都相同；任一不同则重算，
            // 绝不拿过期指纹去判重。
            // 目录列举失败时绝不清空索引：替换时 entities 为空会把 name、importedAt、
            // contentHash 全部抹掉，文件虽还在磁盘上，原始文件名与入库时间却永久丢失。
            // 用一个 COUNT 即可判断旧索引是否非空，无需把整库旧行读进内存。
            if (listingFailed && fileDao.getTotalFileCount() > 0L) {
                PjmLogger.w(TAG, "fullSyncDatabase aborted: category listing failed, keep existing rows")
                return@withLock
            }
            // 逐分类构造实体，最后在写锁内一次性提交：所有分类的「删旧行、插新行」收在同一事务
            // （[FileDao.replaceCategories]），未参与本次同步的分类一行都不动，也不再用整库清表。
            //
            // 必须合并为单事务：每分类各开事务时，重建中途被杀或 OOM 会留下「前几个分类是新行、
            // 其余是旧行」的索引，而本次同步仍算完成，界面看不出异常。
            // 单事务要么全部生效、要么全部回滚，被杀时数据库仍是同步前那份完整索引。
            val entitiesByCategory = LinkedHashMap<String, List<FileEntity>>()
            var done = 0
            filesByCategory.forEach { (category, files) ->
                // 旧行 map 按分类构建、用完即弃：峰值内存从「全库旧行 + 全库新行」
                // 降到「单分类旧行 + 全库新行」，数万行时省下成百 MB 的实体拷贝
                val previous = fileDao.getFilesByCategoryOnce(category).associateBy { it.relativePath }
                val categoryEntities = ArrayList<FileEntity>(files.size)
                files.forEach { f ->
                    // 长循环必须有取消点（#38）：全量同步在几万文件的库里要跑很久，
                    // 没有取消点时用户中途离开（ViewModel 销毁）也停不下来。
                    currentCoroutineContext().ensureActive()
                    // totalCount 为 0（所有分类都为空）时不做除法，避免进度出现 NaN
                    if (totalCount > 0) onProgress(done.toFloat() / totalCount)
                    done++
                    val relativePath = getRelativePath(context, f)
                    val size = f.length()
                    // lastModified 只有这一个含义：磁盘上文件的真实 mtime。
                    // 入库路径（digestFileToEntity）写的也是它，两处必须同义，
                    // 否则重建索引时该列整体漂移，CacheKeys 派生的缩略图 / 感知指纹
                    // 缓存键一次性作废，全库缓存都要重算。
                    val lastModified = f.lastModified()
                    val old = previous[relativePath]
                    // 「文件没变过」只有一条依据：大小与 mtime 都对得上。
                    // 两条指纹各自判断、各自沿用 —— 任何一条变了就重算那一条，
                    // 但绝不清掉另一条（两条指纹若共用一列，一次查重就会把 MD5 抹成感知指纹）。
                    val unchanged = old != null && old.size == size && old.lastModified == lastModified
                    val carriedHash = old?.contentHash?.takeIf { unchanged }
                    val carriedPerceptual = old?.perceptualHash?.takeIf { unchanged }
                    categoryEntities.add(
                        FileEntity(
                            relativePath = relativePath,
                            // 重建索引绝不能把 name 改回磁盘文件名：磁盘名是 UUID 或 PJM_时间戳，
                            // name 存的却是导入时的原名，写错会让一次「修复/找回文件」把全库原名
                            // 清成 UUID，列表里再也看不出文件是什么
                            name = old?.name?.takeIf { it.isNotBlank() } ?: f.name,
                            size = size,
                            category = category,
                            lastModified = lastModified,
                            isImage = FileUtils.isImageFile(f.name),
                            extension = FileUtils.getFileExtension(f.name),
                            contentHash = carriedHash,
                            perceptualHash = carriedPerceptual,
                            // 入库时间同理：丢失只能退回文件时间，图片的 PJM_ 时间命名也会跟着漂移
                            importedAt = old?.importedAt ?: 0L,
                            // 入库日每次同步都按同一规则重算：importedAt 为 0 的老行退回文件时间，
                            // 与迁移和实体里的算法一致，重建索引不会改变热力图的分桶
                            importedDay = FileEntity.importedDayOf(old?.importedAt ?: 0L, lastModified),
                        ),
                    )
                }
                entitiesByCategory[category] = categoryEntities
            }
            withDbWriteLock {
                fileDao.replaceCategories(entitiesByCategory)
            }
        }
    }

    /**
     * 一次性命名迁移：把旧命名容器统一为 `前缀_yyyyMMdd_HHmmss.pjm.N`。
     *
     * 处理两类旧格式：
     * 1. 名字主体的时间是 13 位毫秒（如 `Export_1767225600000.pjm.1`），换算为可读时间
     * 2. 单卷缺省数字后缀（如 `X.pjm`），补全为 `X.pjm.1`
     *
     * - 目标名已存在时跳过，不覆盖、不计失败
     * - 物理改名失败或索引中没有对应记录时回滚改名并计入失败，最后抛异常，
     *   使调用方不写 migration_done，下次启动重试
     * - 同步更新索引的 relativePath 与 name，保留其余字段
     *
     * @return 实际迁移的文件数
     */
    suspend fun migrateLegacyPjmNaming(
        context: Context,
        fileDao: FileDao,
    ): Int =
        withContext(PjmDispatchers.IO) {
            mutex.withLock {
                val root = File(context.filesDir, CABINET_ROOT)
                // 收集所有含 .pjm 的文件（X.pjm 与 X.pjm.N）；非容器由 legacyToCanonicalName 原样返回而被跳过
                // 遍历失败**不能**当成「没有需要迁移的文件」：
                // getOrDefault(emptyList()) 会把异常吞掉、返回 0，
                // 调用方随即写下 migration_done —— 迁移永久不再重试（#35）。
                // 失败必须上抛，让调用方不写迁移标志，下次启动重试。
                val containers =
                    runCatching {
                        root.walkTopDown().filter { it.isFile && it.name.contains(".pjm") && !isTransientFile(it) }.toList()
                    }.getOrElse { failure ->
                        throw IOException("命名迁移扫描失败：" + failure.javaClass.simpleName, failure)
                    }
                if (containers.isEmpty()) return@withLock 0

                var count = 0
                var failed = 0
                containers.forEach { file ->
                    val dir =
                        file.parentFile ?: run {
                            failed++
                            return@forEach
                        }
                    val legacyName = file.name
                    val canonicalName = legacyToCanonicalName(legacyName) ?: return@forEach
                    if (canonicalName == legacyName) return@forEach // 已是规范命名
                    val target = File(dir, canonicalName)
                    if (target.exists()) {
                        PjmLogger.w(TAG, "命名迁移跳过（目标已存在，避免覆盖）: $legacyName -> $canonicalName")
                        return@forEach
                    }
                    val oldRel = getRelativePath(context, file)
                    val renamed = runCatching { file.renameTo(target) }.getOrDefault(false)
                    if (!renamed) {
                        failed++
                        PjmLogger.w(TAG, "命名迁移失败（重命名失败）: $legacyName -> $canonicalName")
                        return@forEach
                    }
                    // 在同一事务内把索引的 oldRel 更新为 newPath，其余字段保持不变。
                    // 索引更新失败时必须把文件改回原名：否则下次重试会因文件已是新名而跳过，
                    // 数据库将永远指向旧路径，界面读不到文件。
                    //
                    // 必须依据实际更新的行数判断成败，不能只看是否抛异常：
                    // renameRelativePath 是 UPDATE ... WHERE，索引中没有 oldRel 时它不报错、只影响 0 行。
                    // 把「磁盘已改名、库里无行」当成功会让文件从所有列表消失，
                    // 而迁移标志已置位，再也不会自动重试。
                    // targetFileExistedBeforeRename=false：上面已经确认目标文件在本次改名之前
                    // 并不存在（存在就跳过不覆盖了），所以目标路径上若有数据库行，它索引的是个
                    // 已经不存在的旧文件，属于可以安全清理的陈旧记录。
                    val movedRows =
                        runCatching {
                            fileDao.renameRelativePath(
                                oldRel,
                                getRelativePath(context, target),
                                target.name,
                                targetFileExistedBeforeRename = false,
                            )
                        }.getOrDefault(0)
                    if (movedRows <= 0) {
                        // 索引里没有这条记录：把磁盘改回原名，让文件至少还能被下次全量同步扫回来。
                        val rollbackOk = runCatching { target.renameTo(file) }.getOrDefault(false)
                        if (!rollbackOk) {
                            // 回滚同样失败：磁盘是新名、库里无对应行，属严重不一致，必须让用户知晓
                            PjmLogger.e(
                                TAG,
                                "命名迁移严重错误：$legacyName 已改名但索引里没有对应记录（更新 $movedRows 行）且回滚失败，文件与数据库不一致！",
                            )
                        } else {
                            PjmLogger.w(TAG, "命名迁移已回滚（索引中没有该路径的记录，更新 $movedRows 行）: $legacyName")
                        }
                        failed++
                        return@forEach
                    }
                    count++
                }
                if (failed > 0) {
                    // 抛出使调用方不写 migration_done，下次启动自动重试剩余文件；已改名的文件幂等，不受影响
                    throw IOException("命名迁移未完成：$failed 个文件失败（已成功 $count 个）")
                }
                if (count > 0) {
                    triggerRefresh()
                    PjmLogger.i(TAG, "命名迁移完成：$count 个旧命名文件已统一为 前缀_yyyyMMdd_HHmmss.pjm.N 格式")
                }
                count
            }
        }

    /**
     * 把一批文件从 [fromCategory] 搬到 [toCategory]：**磁盘与索引同时迁移**。
     *
     * 为什么必须搬磁盘：全量同步（[fullSyncDatabase]）是按**目录**重建索引的，
     * category 完全由文件所在目录决定。只改数据库标签不搬文件时，
     * 用户一旦点「重建索引」或触发找回，被迁移的文件会静默回到原分类，
     * 而一次性迁移标志已置位、不会再跑第二次 —— 迁移等于永久失效，
     * 用户看到的是「分类里的文件凭空消失」（其实是被搬回去了）。
     *
     * 每个文件按「先改名、再更新索引」的顺序处理，索引更新影响 0 行时回滚磁盘改名，
     * 与 [migrateLegacyPjmNaming] 保持同一套一致性策略。
     *
     * @param shouldMove 依据文件名判断该文件是否应搬到新分类；返回 false 表示跳过
     * @return 成功迁移的文件数
     */
    suspend fun migrateCategoryOnDisk(
        context: Context,
        fileDao: FileDao,
        fromCategory: String,
        toCategory: String,
        shouldMove: (String) -> Boolean,
    ): Int =
        withContext(PjmDispatchers.IO) {
            mutex.withLock {
                val fromDir = CabinetPaths.getCategoryDir(context, fromCategory)
                val toDir = CabinetPaths.getCategoryDir(context, toCategory)
                // 列举失败**不能**当成「没有候选文件」：
                // 用 .orEmpty() 会吞掉异常，迁移标志照样置位，
                // 这次迁移就永久失效了（#36）。失败必须上抛。
                val candidates =
                    runCatching { fromDir.listFiles()?.filter { it.isFile && !isTransientFile(it) } }
                        .getOrElse { failure ->
                            throw IOException("分类迁移列举失败：" + failure.javaClass.simpleName, failure)
                        }
                        ?: throw IOException("分类迁移列举失败：目录不可读")
                var moved = 0
                var failed = 0
                candidates.forEach { file ->
                    if (!shouldMove(file.name)) return@forEach
                    val target = File(toDir, file.name)
                    if (target.exists()) {
                        // 目标已有同名文件：正常不会发生（物理名带 UUID）。
                        // 这种情况**不可重试自愈**（磁盘状态不会自己变），不能计入 failed ——
                        // 计了就会每次冷启动重跑整目录、再抛一次、迁移标志永远不置位。
                        // 与 migrateLegacyPjmNaming 的处理一致：只记警告并跳过。
                        PjmLogger.w(TAG, "分类迁移跳过（目标已存在）: ${file.name} -> $toCategory")
                        return@forEach
                    }
                    val oldRel = CabinetPaths.getRelativePath(context, file)
                    val newRel = CabinetPaths.getRelativePath(context, target)
                    if (!runCatching { file.renameTo(target) }.getOrDefault(false)) {
                        failed++
                        PjmLogger.w(TAG, "分类迁移失败（改名失败）: ${file.name} -> $toCategory")
                        return@forEach
                    }
                    // 走 withDbWriteLock 并调用**单事务**的 renameRelativePathAndCategory：
                    // 直接调 DAO 会绕过全库写锁（与 replaceCategories 等并发），
                    // 而「改路径」与「改分类」拆成两次事务时，进程在中间被杀会留下
                    // 「文件已搬到新目录、索引仍指向旧目录」—— 文件从所有列表消失。
                    val updatedRows =
                        withDbWriteLock {
                            runCatching {
                                fileDao.renameRelativePathAndCategory(
                                    oldPath = oldRel,
                                    newPath = newRel,
                                    newName = file.name,
                                    category = toCategory,
                                    targetFileExistedBeforeRename = false,
                                )
                            }.getOrDefault(0)
                        }
                    if (updatedRows > 0) {
                        moved++
                    } else {
                        // 索引里没有这条记录：把文件改回去，保持两边一致
                        if (!runCatching { target.renameTo(file) }.getOrDefault(false)) {
                            PjmLogger.e(TAG, "分类迁移严重错误：${file.name} 已改名但索引无对应记录且回滚失败")
                        }
                        failed++
                    }
                }
                if (failed > 0) {
                    // 不吞掉失败：调用方据此不写迁移标志，下次启动重试剩余文件
                    throw IOException("分类迁移未完成：$failed 个文件失败（已成功 $moved 个）")
                }
                if (moved > 0) triggerRefresh()
                moved
            }
        }

    /**
     * 旧式容器名转换为规范名，委托 [CabinetNaming.legacyToCanonicalName]。
     *
     * @return 规范名；已是规范名时返回原名；非 PJM 容器返回 null
     */
    private fun legacyToCanonicalName(name: String): String? = CabinetNaming.legacyToCanonicalName(name)

    // ===== 健康扫描（完整性、查重、指纹）：转发到 CabinetScanner =====
    suspend fun checkIntegrity(
        context: Context,
        fileDao: FileDao,
        onProgress: (Float) -> Unit,
    ): IntegrityReport = CabinetScanner.checkIntegrity(context, fileDao, onProgress)

    suspend fun findDuplicateFiles(
        context: Context,
        fileDao: FileDao,
        onProgress: (Float) -> Unit,
    ): List<DuplicateGroup> = CabinetScanner.findDuplicateFiles(context, fileDao, onProgress)

    /**
     * 图片感知查重：找出内容相同但分辨率不同的图片，例如原图与聊天软件缩略图。
     *
     * 实现位于 [CabinetScanner.findSimilarImages]。
     */
    suspend fun findSimilarImages(
        context: Context,
        fileDao: FileDao,
        onProgress: (Float) -> Unit,
    ): List<DuplicateGroup> = CabinetScanner.findSimilarImages(context, fileDao, onProgress)

    suspend fun packUrisWithSplitting(
        context: Context,
        uris: List<Uri>,
        category: String,
        baseName: String,
        fileDao: FileDao,
        onProgress: (Float) -> Unit,
    ): Result<Int> = CabinetPackager.packUrisWithSplitting(context, uris, category, baseName, fileDao, onProgress)

    suspend fun packUrisSingle(
        context: Context,
        uris: List<Uri>,
        category: String,
        baseName: String,
        fileDao: FileDao,
        onProgress: (Float) -> Unit = {},
    ): Result<File> = CabinetPackager.packUrisSingle(context, uris, category, baseName, fileDao, onProgress)

    fun calculateHash(file: File): String? = CabinetScanner.calculateHash(file)

    fun calculateHash(input: InputStream): String? = CabinetScanner.calculateHash(input)

    fun calculateVideoFingerprint(file: File): String? = CabinetScanner.calculateVideoFingerprint(file)

    /** 64 位 dHash：缩放到 9x8 灰度后逐像素比较生成感知哈希，图片与视频指纹共用 */
    internal fun dHash64(bitmap: Bitmap): String = CabinetScanner.dHash64(bitmap)

    private fun InputStream.copyTo(os: OutputStream) {
        val buf = acquireBuffer()
        try {
            var r: Int
            while (read(buf).also { r = it } != -1) os.write(buf, 0, r)
        } finally {
            releaseBuffer(buf)
        }
    }
}

/**
 * 单个并发任务的进度状态。
 *
 * @property taskId 任务标识：同 id 防连点，不同 id 可并行显示
 */
data class OperationTask(
    val taskId: String = "default",
    val progress: Float = 0f,
    val message: String = "",
    val isActive: Boolean = false,
    val isError: Boolean = false,
    val isIndeterminate: Boolean = false, // 不确定进度（如扫描遍历），UI 显示无限循环条而非百分比
    // 阶段边界：累计百分比、升序，最后一项为 1f。非空时界面把进度条切成若干彩色分段，
    // 已完成分段各自着色，用户能看出当前阶段与剩余阶段。空列表即普通单色进度条。
    val stages: List<Float> = emptyList(),
)

/**
 * 重复内容分组，即查重结果。
 *
 * 组内包含全部成员（含建议保留的原图），供界面双图对比，由用户确认后再勾选删除。
 *
 * @property members 组内全部文件，按保留优先级排序，第一位为推荐保留项
 * @property recommendedDelete 建议删除的 relativePath 集合，界面默认勾选
 */
data class DuplicateGroup(
    val members: List<FileEntity>,
    val recommendedDelete: Set<String>,
)

/**
 * 带全局写锁的 upsert 扩展：与全量同步的按分类替换串行，
 * 避免「删分类到插入」之间的窗口把刚入库的行删掉。
 */
internal suspend fun FileDao.upsertLocked(entity: FileEntity) = CabinetManager.withPublishLock { upsert(entity) }

internal suspend fun FileDao.upsertAllLocked(entities: List<FileEntity>) = CabinetManager.withPublishLock { upsertAll(entities) }
