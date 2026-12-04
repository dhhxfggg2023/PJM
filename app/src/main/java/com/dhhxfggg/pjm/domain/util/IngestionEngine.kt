package com.dhhxfggg.pjm.domain.util

import android.content.Context
import android.net.Uri
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.db.FileDao
import com.dhhxfggg.pjm.data.db.TakeoverJobDao
import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.data.model.TakeoverJobEntity
import com.dhhxfggg.pjm.data.model.TakeoverStatus
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream
import java.io.*
import java.util.Arrays
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

/**
 * 入库引擎：把分享或接管的 URI 内容写入资源柜并建立索引。
 *
 * 容器、压缩包与普通文件统一走 [processRecursiveStream] 递归识别；
 * 每个 URI 的产物先进独占列表，确认落盘成功后才并入批次，避免删除没有副本的源文件。
 */
object IngestionEngine {
    /**
     * 容器文件名形态：`X.pjm` 或分卷 `X.pjm.N`（N 为数字）。
     *
     * 匹配范围刻意收窄：只认 `.pjm` 结尾或 `.pjm.` 后接数字，避免把 a.pjm.zip 这类普通文件误判为容器。
     */
    private val PJM_NAME_PATTERN = Regex(""".*\.pjm(\.\d+)?$""", RegexOption.IGNORE_CASE)

    private const val TAG = "IngestionEngine"

    /** 入库任务进度 id */
    private const val TASK_STORE = "store"
    private val IO_BUFFER_SIZE = CabinetManager.ADAPTIVE_BUFFER_SIZE

    /**
     * mark 上限。`openPjmContent` 最多预读 5 字节（magic 与版本字节），
     * 这里留出余量，使失败时仍能 `reset()` 回到流起点。
     */
    private const val MARK_LIMIT = 2048

    private const val MAX_RECURSION_DEPTH = 10

    private val jobSemaphore = Semaphore(CabinetManager.MAX_PARALLEL_TASKS)

    suspend fun store(
        context: Context,
        uris: List<Uri>,
        password: String? = null,
        fileDao: FileDao,
        onStatus: (String) -> Unit = {},
        onProgress: (Float) -> Unit = {},
        onUnsupported: (Uri, String) -> Unit = { _, _ -> },
        /** 分享入库时传入，与接管服务共用去重账本；接管路径已自行登记，此处不传 */
        takeoverJobDao: TakeoverJobDao? = null,
    ): IngestionSummary =
        withContext(CabinetManager.PjmDispatchers.IO) {
            val totalBytes = uris.sumOf { FileUtils.getFileSize(context, it) }.coerceAtLeast(1L)
            val globalProcessedBytes = AtomicLong(0L)
            val failedCount = AtomicInteger(0)

            val settings = SettingsManager.getSettingsFlow(context).first()
            val isAutoExtractEnabled = settings.isArchiveAutoExtractionEnabled

            // 顶部横幅进度（独立任务 id，可与其他任务并行）
            CabinetManager.updateProgress(0.02f, context.getString(R.string.status_storing), taskId = TASK_STORE)

            var lastReportedProgress = -1f
            var lastReportTime = 0L

            fun reportProgress(processedInThisStep: Long) {
                if (processedInThisStep <= 0) return
                val totalProcessed = globalProcessedBytes.addAndGet(processedInThisStep)
                val currentProgress = (totalProcessed.toFloat() / totalBytes).coerceIn(0f, 1f)
                val currentTime = System.currentTimeMillis()
                if ((currentProgress - lastReportedProgress >= 0.01f) || (currentTime - lastReportTime > 500)) {
                    onProgress(currentProgress)
                    // 同步到顶部横幅
                    CabinetManager.updateProgress(currentProgress, context.getString(R.string.status_storing), taskId = TASK_STORE)
                    lastReportedProgress = currentProgress
                    lastReportTime = currentTime
                }
            }

            val collectedEntities = java.util.Collections.synchronizedList(mutableListOf<FileEntity>())
            // 只记录以普通文件入库成功的源 uri；容器解密入库的不记录，避免进入「删除原件」询问
            val deletableOriginals = Collections.synchronizedList(mutableListOf<Uri>())
            val passwordChars = password?.toCharArray()

            // 真正写入数据库的条数（与 collectedEntities.size 可能不同：取消/失败时不会被写入）
            var importedCount = 0
            // 因「已由接管服务处理过」而跳过的条数。必须如实上报：
            // 旧实现把 skipped 固定成 0，界面显示「成功 0 · 跳过 0」，
            // 用户看到的是一次既没成功也没跳过的静默失败。
            val skippedCount = AtomicInteger(0)
            var cancelled = false
            // 本批次是否已真正提交进数据库。为 true 时文件已是库内正式资产，
            // 取消与异常路径必须先判断它再决定回滚：否则「已提交 + 随后被取消」会留下库中行、
            // 删掉磁盘副本，变成用户点不开的幽灵记录。
            var committed = false

            // 本批次已占位、需等 upsertAll 成功后才置 IMPORTED 的账本键。
            // 不能在单个 URI 落盘成功时就置 IMPORTED：批量写入在批次末尾才执行，
            // 末尾抛异常（空间不足、DB 忙、被取消）时副本会被回滚，账本却仍是 IMPORTED，
            // 接管服务此后见到该键就跳过，这个文件再也导不进来。因此先收集，成功后统一置位。
            val importedJobKeys = Collections.synchronizedSet(mutableSetOf<String>())

            try {
                coroutineScope {
                    // 用并发 Set 的 add() 返回值做原子占位。
                    // 先 contains 判断、末尾再 add 时，输入列表中的重复 URI（分享器重复投递、
                    // 多选去重失效）会让两个协程同时通过检查，同一文件被导入两次，两份副本都留在库里。
                    val processedUris = ConcurrentHashMap.newKeySet<Uri>()

                    uris.forEach { uri ->
                        launch {
                            jobSemaphore.withPermit {
                                if (CabinetManager.isTaskCancelled(TASK_STORE)) {
                                    throw CancellationException("入库已取消")
                                }
                                if (!processedUris.add(uri)) {
                                    // 同一批次里的重复 URI（分享器重复投递、多选去重失效）：算一次跳过，
                                    // 否则「成功 + 跳过」对不上用户选中的张数。
                                    skippedCount.incrementAndGet()
                                    return@withPermit
                                }
                                // 与接管服务共用去重账本：同一文件已由接管路径**收尾**时直接跳过，
                                // 避免「源文件已被删除、导入失败」的误报。
                                //
                                // 但 DELETE_FAILED 不能跳过：它的含义是「已入库，但原文件还在相册」。
                                // 用户再次导入这张还在的原图，恰恰说明他想要这份文件 —— 旧实现
                                // 不分状态一律跳过，这类文件既进不了库、界面还显示「跳过 0」，
                                // 等于静默吞掉用户的导入请求。库内文件按 UUID 命名，重复导入不会覆盖。
                                val dao = takeoverJobDao
                                val jobKey = dao?.let { FileUtils.takeoverKey(context, uri) }
                                if (dao != null && jobKey != null) {
                                    val existing = dao.findByAnyUri(listOf(jobKey, uri.toString()))
                                    if (IngestionSkipPolicy.shouldSkip(existing?.status)) {
                                        // 只有真正收尾的状态才跳过：IMPORTED/PENDING/IMPORT_FAILED 表示
                                        // 「这个文件已由接管通道接管」，重复导入会因为源已被删而误报失败。
                                        // DELETE_FAILED 例外，理由见上方注释。
                                        PjmLogger.i(TAG, "已由接管服务处理，分享导入跳过: $uri (status=" + existing?.status + ")")
                                        skippedCount.incrementAndGet()
                                        return@withPermit // 不增加 failedCount，也不登记为可删
                                    }
                                    // 占位：接管服务见到 PENDING 会跳过，避免重复处理
                                    dao.upsert(TakeoverJobEntity(uri = jobKey, status = TakeoverStatus.PENDING))
                                }
                                val name = FileUtils.getFileName(context, uri)
                                // 只认「.pjm 结尾」与「.pjm.<数字>」分卷：用 contains(".pjm.") 判断会把
                                // a.pjm.zip、x.pjm.mp4 当成容器，走 strict 分支后解包失败直接抛错，
                                // 既未解密也未被当作普通文件入库
                                val nameIsPjm = PJM_NAME_PATTERN.matches(name)
                                // 分享器可能改名或丢失后缀，仅靠文件名会漏判，使容器被当成普通文件
                                // 存入 others 分类。名字不像 pjm 时再做内容级魔数检测，命中即按容器解密。
                                val isPjm = nameIsPjm || CryptoUtils.isPjmUri(context, uri)
                                // 导入时不过滤库中已存在的重复文件：文件按 UUID 命名，互不冲突，
                                // 去重只在用户手动执行「清除重复内容」时进行。
                                // 每个 URI 的产物先收进独占的局部列表，只有确认至少落盘一个实体，
                                // 才并入全局列表并允许删除源文件；否则会删掉没有副本的原件，数据永久丢失。
                                val uriEntities = mutableListOf<FileEntity>()
                                try {
                                    if (isPjm) {
                                        // 每个 .pjm.N 分卷都是独立完整的容器（magic + 完整 ZIP，XOR 从 0 开始），
                                        // 单独解密入库即可，无需拼接，丢失其它分卷不影响本卷。
                                        // strictPjm=true：魔数命中但解压失败时直接报错，
                                        // 不把加密原始数据当普通文件入库而污染 others 分类。
                                        onStatus(context.getString(R.string.status_decrypting, name))
                                        context.contentResolver.openInputStream(uri)?.use { input ->
                                            val progressInput = ProgressInputStream(input) { reportProgress(it) }
                                            processRecursiveStream(
                                                context,
                                                name,
                                                progressInput,
                                                uriEntities,
                                                fileDao,
                                                onStatus,
                                                failedCount,
                                                0,
                                                strictPjm = true,
                                            )
                                        }
                                    } else {
                                        onStatus(context.getString(R.string.status_ingesting_file, name))
                                        var handled = false
                                        if (FileUtils.isArchiveFile(name) && isAutoExtractEnabled) {
                                            // 解出的条目只写进 uriEntities，整体成功后才在末尾并入全局列表；
                                            // 中途失败由 shredEntities 回滚，不污染数据库
                                            try {
                                                // 用户没给密码时，先拿「之前成功用过的密码」逐个试一遍。
                                                // 这是用户明确要求的行为：同一个加密包反复导入不该每次都问。
                                                // 命中时必须让用户知道 —— 否则会误以为文件本身没密码。
                                                var autoUsedPassword: String? = null
                                                val outcome =
                                                    extractWithRememberedPassword(
                                                        context = context,
                                                        uri = uri,
                                                        explicitPassword = passwordChars,
                                                        archiveName = name,
                                                        onStatus = onStatus,
                                                        onProgress = { reportProgress(it) },
                                                        onAutoPassword = { autoUsedPassword = it },
                                                    ) { entryName, inputStream ->
                                                        processRecursiveStream(
                                                            context,
                                                            entryName.substringAfterLast('/'),
                                                            inputStream,
                                                            uriEntities,
                                                            fileDao,
                                                            onStatus,
                                                            failedCount,
                                                            1,
                                                        )
                                                    }
                                                when (outcome) {
                                                    SevenZipUtils.ExtractOutcome.EXTRACTED -> {
                                                        handled = true
                                                        autoUsedPassword?.let { pwd ->
                                                            // 用户没有主动输密码，是软件用记住的密码解开的：
                                                            // 必须明确告知，否则用户会以为这个包本来就没加密。
                                                            ArchivePasswordStore.touch(context, pwd)
                                                            CabinetManager.notifyResult(
                                                                OperationResult.AutoPasswordUsed(name, pwd.length),
                                                            )
                                                        }
                                                    }
                                                    SevenZipUtils.ExtractOutcome.NOT_AN_ARCHIVE -> {
                                                        // 名字像压缩包但内容不是：丢弃局部产物，改为按普通文件入库
                                                        shredEntities(context, uriEntities)
                                                        uriEntities.clear()
                                                    }
                                                    SevenZipUtils.ExtractOutcome.FAILED -> {
                                                        // 解压真失败：回滚半成品，原压缩包按普通文件保住，并计入失败数，
                                                        // 用户必须知道它没有被展开
                                                        shredEntities(context, uriEntities)
                                                        uriEntities.clear()
                                                        PjmLogger.e(TAG, "压缩包解压失败，已按原文件入库: $name")
                                                        onStatus(context.getString(R.string.status_archive_failed, name))
                                                        failedCount.incrementAndGet()
                                                    }
                                                }
                                            } catch (e: SevenZipUtils.EncryptedArchiveException) {
                                                shredEntities(context, uriEntities)
                                                uriEntities.clear()
                                                // 必须撤销本 URI 的 PENDING 占位：这次导入因「需要密码」中止，
                                                // 尚未落库。若留着 PENDING，用户输入密码重试时会被
                                                // IngestionSkipPolicy.shouldSkip(PENDING) 静默跳过 ——
                                                // 表现就是弹了密码框、输了密码却什么都没导入。
                                                if (dao != null && jobKey != null) dao.deleteByUri(jobKey)
                                                CabinetManager.notifyResult(OperationResult.PasswordRequired(e.fileName, listOf(uri)))
                                                return@withPermit
                                            } catch (e: Exception) {
                                                shredEntities(context, uriEntities)
                                                uriEntities.clear()
                                                throw e
                                            }
                                        }
                                        if (!handled) {
                                            context.contentResolver.openInputStream(uri)?.use { input ->
                                                val progressInput = ProgressInputStream(input) { reportProgress(it) }
                                                processRecursiveStream(
                                                    context,
                                                    name,
                                                    progressInput,
                                                    uriEntities,
                                                    fileDao,
                                                    onStatus,
                                                    failedCount,
                                                    0,
                                                )
                                            }
                                        }
                                    }
                                    if (uriEntities.isNotEmpty()) {
                                        collectedEntities.addAll(uriEntities)
                                        if (!isPjm) deletableOriginals.add(uri)
                                        // 账本收尾推迟到 upsertAllLocked 成功之后（见 importedJobKeys）：
                                        // 此刻只是落盘成功，尚未入库
                                        if (dao != null && jobKey != null) importedJobKeys.add(jobKey)
                                    } else {
                                        failedCount.incrementAndGet()
                                        // 未产出实体：撤销账本占位，使接管服务仍有机会处理该文件
                                        if (dao != null && jobKey != null) dao.deleteByUri(jobKey)
                                        PjmLogger.w(TAG, "未产出任何实体，源 URI 不列入可删除: $name")
                                    }
                                } catch (e: Exception) {
                                    shredEntities(context, uriEntities)
                                    if (dao != null && jobKey != null) dao.deleteByUri(jobKey)
                                    if (e is CancellationException) throw e
                                    PjmLogger.e(TAG, "Processing fail: $name", e)
                                    failedCount.incrementAndGet()
                                }
                            }
                        }
                    }
                }
                if (collectedEntities.isNotEmpty()) {
                    onStatus(context.getString(R.string.status_updating_index))
                    fileDao.upsertAllLocked(collectedEntities)
                    // 只有批量写入真正成功，这些文件才算已入库
                    committed = true
                    importedCount = collectedEntities.size
                    // 行已入库后才把账本标记为 IMPORTED，使账本与磁盘一致。
                    // 放在批量写入之后、指纹预热之前：预热是异步尽力而为的，失败不影响「已入库」这一事实。
                    markJobKeysImported(takeoverJobDao, importedJobKeys)
                    importedJobKeys.clear()
                    // 预先算好图片感知指纹：只计算、不比对，不触发查重
                    FingerprintWarmer.warm(context, collectedEntities)
                }
            } catch (e: CancellationException) {
                // 取消必须向上传播，并清理「已落盘但未入库」的文件。
                // 把 CancellationException 当普通异常吞掉时，finally 仍上报全部完成与 100%，
                // 而 imported 是根本没入库的数量：磁盘上留下用户看不见也删不掉的孤儿明文，界面却显示成功。
                cancelled = true
                // 已提交的批次不能回滚：行已在库里，再删磁盘副本就成了幽灵记录
                if (!committed) {
                    shredEntities(context, collectedEntities)
                    // 副本已删除，账本占位必须一并撤销：残留的 PENDING 会让接管服务把它当作
                    // 「正在导入」跳过，需等超时才自愈；删除记录后该文件在下一轮或换入口都能重新入库。
                    rollbackJobKeys(takeoverJobDao, importedJobKeys)
                }
                // 库内副本已被物理删除，原件不能交给调用方删除
                deletableOriginals.clear()
                throw e
            } catch (e: Exception) {
                PjmLogger.e(TAG, "Storage fail, cleaning up...", e)
                // 顶层失败必须回填失败计数：只打日志时 finally 仍上报全部完成与 100%，
                // 界面显示成功，实际一个都没入库。被回滚的实体计入失败，全无产出时至少记 1 次。
                // 已提交的批次不回滚也不计失败：库中行与磁盘文件一致。
                if (!committed) {
                    failedCount.addAndGet(collectedEntities.size.coerceAtLeast(1))
                    shredEntities(context, collectedEntities)
                    // 同取消路径：副本已回滚，账本占位必须一并撤销，否则该文件会被永久跳过
                    rollbackJobKeys(takeoverJobDao, importedJobKeys)
                }
                // 必须清空 deletableOriginals：上面的回滚已删掉全部已落盘副本，
                // 但该列表在单个 URI 落盘时就已登记。不清空时调用方会据 deletableUris
                // 认为库内有副本而删掉原件，最终两边都不存在。
                deletableOriginals.clear()
            } finally {
                passwordChars?.let { java.util.Arrays.fill(it, '0') }
                if (!cancelled) {
                    onStatus(context.getString(R.string.status_all_tasks_complete))
                    onProgress(1f)
                    // 顶部横幅完成提示
                    CabinetManager.updateProgress(1f, context.getString(R.string.status_all_tasks_complete), taskId = TASK_STORE)
                }
                CabinetManager.triggerRefresh()
            }
            IngestionSummary(
                imported = importedCount,
                skipped = skippedCount.get(),
                failed = failedCount.get(),
                deletableUris = deletableOriginals.toList(),
            )
        }

    /**
     * 解压一个压缩包：优先用用户本次输入的密码，否则依次尝试「记住的密码」。
     *
     * 为什么要逐个试而不是只试一个：用户可能攒了多个压缩包密码。命中即返回，
     * 并把命中的密码通过 [onAutoPassword] 上报，让界面提示「用的是保存的密码」。
     *
     * 全部试完仍解不开时，抛 [SevenZipUtils.EncryptedArchiveException] 让调用方弹密码框 ——
     * 这与「用户主动输错密码」走同一条恢复路径，界面不需要区分。
     */
    private suspend fun extractWithRememberedPassword(
        context: Context,
        uri: Uri,
        explicitPassword: CharArray?,
        archiveName: String,
        onStatus: (String) -> Unit,
        onProgress: (Long) -> Unit,
        onAutoPassword: (String) -> Unit,
        onEntry: suspend (String, InputStream) -> Unit,
    ): SevenZipUtils.ExtractOutcome {
        if (explicitPassword != null) {
            val outcome = SevenZipUtils.extractArchive(context, uri, explicitPassword, onStatus, onProgress, onEntry)
            // 用户自己输的密码成功解开：记下来供下次自动尝试
            if (outcome == SevenZipUtils.ExtractOutcome.EXTRACTED) {
                ArchivePasswordStore.remember(context, String(explicitPassword))
            }
            return outcome
        }
        val candidates = ArchivePasswordStore.candidates(context)
        if (candidates.isEmpty()) {
            return SevenZipUtils.extractArchive(context, uri, null, onStatus, onProgress, onEntry)
        }
        // 先试记住的密码；第一个失败后不再重复检查「是不是压缩包」的判定逻辑，
        // 由 extractArchive 自己保证每次调用互不影响。
        candidates.forEachIndexed { index, candidate ->
            val chars = candidate.toCharArray()
            try {
                val outcome = SevenZipUtils.extractArchive(context, uri, chars, onStatus, onProgress, onEntry)
                if (outcome == SevenZipUtils.ExtractOutcome.EXTRACTED) {
                    onAutoPassword(candidate)
                    return outcome
                }
                // 不是「需要密码」而是别的问题（不是压缩包/真损坏）：直接返回，别再试密码
                return outcome
            } catch (_: SevenZipUtils.EncryptedArchiveException) {
                // 这个密码不对，试下一个；最后一个失败时把异常抛给调用方弹密码框
                if (index == candidates.lastIndex) {
                    throw SevenZipUtils.EncryptedArchiveException(archiveName)
                }
            } finally {
                Arrays.fill(chars, '0')
            }
        }
        return SevenZipUtils.extractArchive(context, uri, null, onStatus, onProgress, onEntry)
    }

    /**
     * 批次入库成功后，把本批次占位的账本键统一置为 IMPORTED。
     *
     * 逐条失败只记日志：账本的作用是避免重复处理同一文件，个别行更新失败最多让对应源文件
     * 在下一轮被重新检查一次（幂等，文件按 UUID 命名，不会重复入库），
     * 不能因这个收尾动作把已入库的整批结果回报成失败。
     */
    private suspend fun markJobKeysImported(
        dao: TakeoverJobDao?,
        keys: Collection<String>,
    ) {
        if (dao == null || keys.isEmpty()) return
        // 必须用 NonCancellable：这是在为已入库结果补记账，调用方此刻取消协程不能中断它，
        // 否则会重新出现「库中有行、账本仍是占位」的状态
        withContext(NonCancellable) {
            keys.forEach { key ->
                runCatching { dao.updateStatus(key, TakeoverStatus.IMPORTED) }
                    .onFailure { PjmLogger.w(TAG, "账本标记 IMPORTED 失败（不影响已入库结果）: $key", it) }
            }
        }
    }

    /**
     * 回滚本批次占位的账本键，在批次级取消或失败时调用。
     *
     * 此时磁盘副本已被 [shredEntities] 删除，库中无对应行；账本若停在占位状态，
     * 接管服务会把它当成已处理而永久跳过。删除记录即可让下一次扫描重新走完整流程。
     */
    private suspend fun rollbackJobKeys(
        dao: TakeoverJobDao?,
        keys: Collection<String>,
    ) {
        if (dao == null || keys.isEmpty()) return
        // 必须用 NonCancellable：本段从取消路径调用，协程已是取消状态，
        // 直接访问数据库会立刻抛 CancellationException，回滚等于没有执行
        withContext(NonCancellable) {
            keys.forEach { key ->
                runCatching { dao.deleteByUri(key) }
                    .onFailure { PjmLogger.w(TAG, "账本占位回滚失败（该文件可能被跳过一轮）: $key", it) }
            }
        }
    }

    /**
     * 回滚一批已写盘但尚未入库的实体：物理删除对应文件。
     *
     * 用于压缩包解压失败或不是有效压缩包时清理半成品，避免残缺内容留在资源柜。
     */
    private fun shredEntities(
        context: Context,
        entities: List<FileEntity>,
    ) {
        entities.forEach { entity ->
            runCatching { CabinetManager.shredFile(CabinetManager.getFileFromEntity(context, entity)) }
        }
    }

    private suspend fun processRecursiveStream(
        context: Context,
        name: String,
        inputStream: InputStream,
        collectedEntities: MutableList<FileEntity>,
        fileDao: FileDao,
        onStatus: (String) -> Unit,
        failedCount: AtomicInteger,
        depth: Int,
        strictPjm: Boolean = false,
    ) {
        if (depth > MAX_RECURSION_DEPTH) {
            // 计一次失败并给出可见状态，不能静默返回：否则嵌套过深的条目凭空消失，
            // 界面仍显示全部完成。父容器其余条目继续处理，不整包中止。
            failedCount.incrementAndGet()
            PjmLogger.w(TAG, "递归深度超过上限（$MAX_RECURSION_DEPTH），跳过条目: $name")
            onStatus(context.getString(R.string.error_processing_failed, name))
            return
        }
        coroutineContext.ensureActive()
        val bis =
            if (inputStream is BufferedInputStream &&
                inputStream.markSupported()
            ) {
                inputStream
            } else {
                BufferedInputStream(inputStream, IO_BUFFER_SIZE)
            }
        var handled = false
        if (bis.markSupported()) {
            bis.mark(MARK_LIMIT)
            // 容器头解析统一交给 CryptoUtils.openPjmContent：
            // 手写「读 4 字节 XOR 后比魔数、再从位置 4 建流」会在容器加入版本字节后静默错位，
            // 把版本字节当成 ZIP 首字节
            val pjmStream =
                try {
                    CryptoUtils.openPjmContent(bis)
                } catch (_: Exception) {
                    null
                }
            // 非 markable 流不会进入上面的分支，也就没有读过字节，可直接按普通文件处理
            var resetOk = !bis.markSupported()
            if (pjmStream != null) {
                try {
                    extractPjmStream(context, pjmStream, collectedEntities, fileDao, onStatus, failedCount, depth + 1)
                    handled = true
                } catch (e: Exception) {
                    if (strictPjm) throw IOException("PJM container corrupted: $name", e)
                    // mark 只保证 MARK_LIMIT 内的回退，而容器解包会读穿它，reset 必然抛异常。
                    // 吞掉异常继续写库等于从流中段开始拼出一个「完整文件」，内容已损坏。
                    // 无法回退就按失败处理，绝不入库。
                    resetOk = runCatching { bis.reset() }.isSuccess
                    if (!resetOk) PjmLogger.w("IngestionEngine", "PJM 解包失败且无法回退流位置: $name", e)
                }
            } else {
                // 不是 PJM 容器（或长度不足）：回退到流的起点，按普通文件处理
                resetOk = runCatching { bis.reset() }.isSuccess
            }
            if (!handled && !resetOk) {
                throw IOException("Corrupted stream (cannot reset after container detection): $name")
            }
        }
        if (!handled) {
            if (strictPjm) throw IOException("Not a valid PJM container: $name")
            CabinetManager.digestFileToEntity(context, name, bis).onSuccess { collectedEntities.add(it) }
        }
    }

    private suspend fun extractPjmStream(
        context: Context,
        inputStream: InputStream,
        collectedEntities: MutableList<FileEntity>,
        fileDao: FileDao,
        onStatus: (String) -> Unit,
        failedCount: AtomicInteger,
        depth: Int,
    ) {
        ZipArchiveInputStream(inputStream, "UTF-8", true, true).use { zais ->
            var ze = zais.nextEntry
            while (ze != null) {
                coroutineContext.ensureActive()
                if (!ze.isDirectory) {
                    // 条目声明了大小时先按它检查空间：写出量不会超过声明值，
                    // 提前拒绝比写到一半 ENOSPC 更安全，后者可能已把磁盘占满
                    if (ze.size > 0) CabinetManager.ensureDiskSpace(context, ze.size)
                    val wrapper =
                        object : FilterInputStream(zais) {
                            override fun close() {}
                        }
                    processRecursiveStream(
                        context,
                        ze.name.substringAfterLast('/'),
                        wrapper,
                        collectedEntities,
                        fileDao,
                        onStatus,
                        failedCount,
                        depth,
                    )
                }
                ze = zais.nextZipEntry
            }
        }
    }

    private class ProgressInputStream(
        val input: InputStream,
        val onBytesRead: (Long) -> Unit,
    ) : InputStream() {
        override fun read(): Int = input.read().also { if (it != -1) onBytesRead(1) }

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int = input.read(b, off, len).also { if (it > 0) onBytesRead(it.toLong()) }

        override fun close() = input.close()

        override fun available(): Int = input.available()
    }
}
