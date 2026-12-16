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

            val settings = SettingsManager.getSettingsFlow(SettingsManager.productionStore(context)).first()
            val isAutoExtractEnabled = settings.isArchiveAutoExtractionEnabled
            // 分卷压缩包：把「一起选中的多卷」当成一个逻辑单元处理。
            // 必须在并发启动之前算完 —— 每一路协程都要知道自己是「集合的首卷」还是「跟着首卷走」，
            // 否则两路会同时去拼同一组卷，各自拼出一个半成品。
            // 关闭「自动解压」时不分组：用户的意图就是原样保存，多卷就该按多个文件入库。
            val splitUnits =
                if (isAutoExtractEnabled) {
                    planSplitUnits(context, uris)
                } else {
                    emptyMap()
                }

            // 顶部横幅进度（独立任务 id，可与其他任务并行）
            CabinetManager.updateProgress(0.02f, context.getString(R.string.status_storing), taskId = TASK_STORE)

            // 进度节流的两个游标：多个并发协程会同时写它们。
            // AtomicFloat 是 Java 9+ 的 API，minSdk 24 的设备上没有；
            // 这里用一个 AtomicReference<Float> 代替，并在同一个 synchronized 里
            // 完成「读-判定-写」，保证并发时不会有两个协程同时通过节流判定（#58）。
            val progressThrottle = ProgressThrottle()

            fun reportProgress(processedInThisStep: Long) {
                if (processedInThisStep <= 0) return
                val totalProcessed = globalProcessedBytes.addAndGet(processedInThisStep)
                val currentProgress = (totalProcessed.toFloat() / totalBytes).coerceIn(0f, 1f)
                val currentTime = System.currentTimeMillis()
                // 节流判定与写入在同一个锁里完成：
                // 并发时只有抢到的那一路会回调进度，不会两个协程同时通过判定（#58）。
                if (progressThrottle.shouldReport(currentProgress, currentTime)) {
                    onProgress(currentProgress)
                    // 同步到顶部横幅
                    CabinetManager.updateProgress(currentProgress, context.getString(R.string.status_storing), taskId = TASK_STORE)
                }
            }

            // 只记录以普通文件入库成功的源 uri；容器解密入库的不记录，避免进入「删除原件」询问
            val deletableOriginals = Collections.synchronizedList(mutableListOf<Uri>())
            val passwordChars = password?.toCharArray()

            // 真正写入数据库的条数（与用户选中的文件数可能不同：跳过/失败的不计入）
            val importedCount = AtomicInteger(0)
            // 因「已由接管服务处理过」而跳过的条数。必须如实上报：
            // 把 skipped 固定成 0，界面会显示「成功 0 · 跳过 0」，
            // 用户看到的是一次既没成功也没跳过的静默失败。
            val skippedCount = AtomicInteger(0)
            var cancelled = false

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
                                // 分卷压缩包：整组由首卷那一路统一处理，其余卷直接退出。
                                // 不能各卷各跑一遍 —— 那样每一卷都会被当成独立文件：
                                // `X.zip.001` 的扩展名是 `001`，最后落进「其他」分类，
                                // 用户选中的是压缩包却解不开（本轮修复的主缺陷）。
                                //
                                // 位置必须在去重账本**之前**：账本按「单个 URI」占位，
                                // 若先给每一卷登记 PENDING 再让其余卷退出，那些 PENDING 没人收尾，
                                // 下次再导入同一批分卷会被 `IngestionSkipPolicy` 静默跳过。
                                val splitUnit = splitUnits[uri]
                                if (splitUnit != null) {
                                    if (uri != splitUnit.leaderUri) return@withPermit
                                    val result =
                                        ingestSplitUnit(
                                            context = context,
                                            unit = splitUnit,
                                            fileDao = fileDao,
                                            onStatus = onStatus,
                                            onProgress = { reportProgress(it) },
                                        )
                                    failedCount.addAndGet(result.failed)
                                    if (result.entities.isNotEmpty()) {
                                        if (commitEntities(context, fileDao, result.entities)) {
                                            importedCount.addAndGet(result.entities.size)
                                            deletableOriginals.addAll(result.deletableUris)
                                        } else {
                                            shredEntities(context, result.entities)
                                            failedCount.incrementAndGet()
                                        }
                                    } else if (result.failed == 0) {
                                        // 一组分卷一个条目都没产出：整体算一次失败，
                                        // 与普通文件的判定口径一致
                                        failedCount.incrementAndGet()
                                    }
                                    return@withPermit
                                }
                                // 与接管服务共用去重账本：同一文件已由接管路径**收尾**时直接跳过，
                                // 避免「源文件已被删除、导入失败」的误报。
                                //
                                // 但 DELETE_FAILED 不能跳过：它的含义是「已入库，但原文件还在相册」。
                                // 用户再次导入这张还在的原图，恰恰说明他想要这份文件 —— 不分状态
                                // 一律跳过会让这类文件既进不了库、界面还显示「跳过 0」，
                                // 等于静默吞掉用户的导入请求。库内文件按 UUID 命名，重复导入不会覆盖。
                                val dao = takeoverJobDao
                                val jobKey = dao?.let { FileUtils.takeoverKey(context, uri) }
                                if (dao != null && jobKey != null) {
                                    val existing = dao.findByAnyUri(listOf(jobKey, uri.toString()))
                                    if (IngestionSkipPolicy.shouldSkip(existing?.status, existing?.createdAt)) {
                                        // 只有真正收尾的状态才跳过：IMPORTED/IMPORT_FAILED 表示
                                        // 「这个文件已由接管通道接管」，重复导入会因为源已被删而误报失败。
                                        // DELETE_FAILED 与崩溃残留的 PENDING 例外，理由见上方注释。
                                        PjmLogger.i(TAG, "已由接管服务处理，分享导入跳过: $uri (status=" + existing?.status + ")")
                                        skippedCount.incrementAndGet()
                                        return@withPermit // 不增加 failedCount，也不登记为可删
                                    }
                                    // 崩溃残留的 PENDING：原文件既没进库也没被删，用户重新分享它时
                                    // 必须删掉旧行、按新文件重新走完整入库流程，否则这次导入永远进不去。
                                    if (existing?.status == TakeoverStatus.PENDING) {
                                        dao.deleteByUri(existing.uri)
                                    }
                                    // 占位：接管服务见到 PENDING 会跳过，避免重复处理。
                                    // 登记时一并记下文件身份（大小 + 修改时间）：
                                    // 账本主键是路径，而路径不是身份 ——
                                    // 没有身份就无法区分「同一个文件」与「同名的新文件」。
                                    dao.register(
                                        TakeoverJobEntity(
                                            uri = jobKey,
                                            status = TakeoverStatus.PENDING,
                                            size = TakeoverFileStat.size(context, uri),
                                            lastModified = TakeoverFileStat.lastModifiedSec(context, uri),
                                        ),
                                    )
                                }
                                val name = FileUtils.getFileName(context, uri)
                                // 只认「.pjm 结尾」与「.pjm.<数字>」分卷：用 contains(".pjm.") 判断会把
                                // a.pjm.zip、x.pjm.mp4 当成容器，走 strict 分支后解包失败直接抛错，
                                // 既未解密也未被当作普通文件入库
                                val nameIsPjm = FileUtils.isPjmFile(name)
                                // 分享器可能改名或丢失后缀，仅靠文件名会漏判，使容器被当成普通文件
                                // 存入 others 分类。名字不像 pjm 时再做内容级魔数检测，命中即按容器解密。
                                val isPjm = nameIsPjm || CryptoUtils.isPjmUri(context, uri)
                                // 导入时不过滤库中已存在的重复文件：文件按 UUID 命名，互不冲突，
                                // 去重只在用户手动执行「清除重复内容」时进行。
                                // 每个 URI 的产物先收进独占的局部列表，只有确认至少落盘一个实体，
                                // 才并入全局列表并允许删除源文件；否则会删掉没有副本的原件，数据永久丢失。
                                val uriEntities = mutableListOf<FileEntity>()
                                // 条目级失败计数（与全局 failedCount 分开）：
                                // 一个 URI 里可能有多个条目，只有部分失败（#57 要求这种失败可见）。
                                // 但「整个 URI 一个条目都没产出」的情况由外层按 1 次失败计，
                                // 两处都加就会把同一个 URI 数成两次失败。
                                val uriFailedCount = AtomicInteger(0)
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
                                                uriFailedCount,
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
                                                        entities = uriEntities,
                                                    ) { entryName, inputStream ->
                                                        processRecursiveStream(
                                                            context,
                                                            entryName.substringAfterLast('/'),
                                                            inputStream,
                                                            uriEntities,
                                                            fileDao,
                                                            onStatus,
                                                            uriFailedCount,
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
                                                        uriFailedCount.incrementAndGet()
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
                                                    // 条目级失败记在 URI 自己的计数上，
                                                    // 末尾再决定要不要并进全局失败数
                                                    uriFailedCount,
                                                    0,
                                                )
                                            }
                                        }
                                    }
                                    if (uriEntities.isNotEmpty()) {
                                        // 逐文件即时入库：用户选中的文件「导进去一个、库里出现一个」。
                                        // 以前整批攒到末尾才 upsertAll，导入期间库是空的、判断「索引与磁盘
                                        // 不一致」的提示还会跳出来；全部成功才落库也意味着中途失败一个，
                                        // 其余已经解好的文件跟着白导。
                                        if (commitEntities(context, fileDao, uriEntities)) {
                                            importedCount.addAndGet(uriEntities.size)
                                            if (!isPjm) deletableOriginals.add(uri)
                                            if (dao != null && jobKey != null) {
                                                markJobKeysImported(takeoverJobDao, listOf(jobKey))
                                            }
                                        } else {
                                            // 写库失败：这一路的副本回滚，账本占位撤销，计一次失败
                                            shredEntities(context, uriEntities)
                                            if (dao != null && jobKey != null) dao.deleteByUri(jobKey)
                                            failedCount.incrementAndGet()
                                        }
                                        // 部分条目失败：这一批整体入库了，但有条目没能进来，
                                        // 必须计入失败数 —— 否则界面显示「全部成功」，
                                        // 用户却发现少了文件（#57）。
                                        failedCount.addAndGet(uriFailedCount.get())
                                    } else {
                                        // 一个条目都没产出：这个 URI 整体算 1 次失败，
                                        // 不再叠加条目级计数（否则同一个 URI 被数成两次）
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
            } catch (e: CancellationException) {
                // 取消必须向上传播。
                // 已经逐条入库的文件保留：它们在库里、磁盘上也有副本，是一致状态。
                // 未入库的半成品由各自那条协程的 catch 回滚（见上面的 shredEntities）。
                cancelled = true
                // 副本可能已被回滚，不能把原件交给调用方删除 —— 宁可少删，不可错删
                deletableOriginals.clear()
                throw e
            } catch (e: Exception) {
                PjmLogger.e(TAG, "Storage fail, cleaning up...", e)
                // 顶层失败必须回填失败计数：只打日志时 finally 仍上报全部完成与 100%，
                // 界面显示成功，实际一个都没入库。已经入库的条目不算失败。
                if (importedCount.get() == 0) failedCount.incrementAndGet()
                // 副本可能已被回滚，同取消路径：不能凭这份列表删原件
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
                imported = importedCount.get(),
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
        /**
         * 本次解压已经写盘的实体列表（由 onEntry 回调写入）。
         *
         * 逐个试密码时必须知道「这次尝试新增了哪些」：某个密码不对时，
         * 7z 的 AES 不校验密码 —— 错误密码解出的乱码能「正常读完」，
         * digestFileToEntity 会成功入库，之后才因 size 不符抛异常。
         * 不清场的话，乱码文件会和正确解出的文件一起被提交入库。
         */
        entities: MutableList<FileEntity>? = null,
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
        return tryPasswordCandidates(
            context = context,
            archiveName = archiveName,
            candidates = candidates,
            entities = entities,
            onAutoPassword = onAutoPassword,
        ) { chars ->
            SevenZipUtils.extractArchive(context, uri, chars, onStatus, onProgress, onEntry)
        }
    }

    /**
     * 逐个尝试候选密码，直到某个密码真的解出内容。
     *
     * ### 为什么每一次尝试都必须隔离
     * 7z 的 AES **不校验密码**：错误密码解出的乱码能「正常读完」，
     * `digestFileToEntity` 会把它当成有效内容写盘入库，之后才因 size 不符抛异常。
     * 不清场的话，乱码文件会和正确解出的文件**一起被提交**（#56）。
     * 所以每次尝试前记下实体数，失败时把这次新增的实体物理删除并从列表移除。
     *
     * ### 为什么把 extract 抽成参数
     * 这条隔离规则是整个入库链路里最容易被后人改坏的一处（改坏了不会报错，
     * 只会安静地往库里塞乱码）。抽成参数后可以单测直接钉住它，
     * 不必依赖 7z 在错误密码下的具体解密行为。
     *
     * @param candidates 候选密码，按尝试顺序排列（最近成功的在前）
     * @param entities 本次尝试写盘的实体列表；为 null 表示调用方不关心
     * @param extract 真正的解压动作
     * @return 解压结果；全部候选都失败时抛 [SevenZipUtils.EncryptedArchiveException]
     */
    internal suspend fun tryPasswordCandidates(
        context: Context,
        archiveName: String,
        candidates: List<String>,
        entities: MutableList<FileEntity>?,
        onAutoPassword: (String) -> Unit,
        extract: suspend (CharArray) -> SevenZipUtils.ExtractOutcome,
    ): SevenZipUtils.ExtractOutcome {
        candidates.forEachIndexed { index, candidate ->
            val chars = candidate.toCharArray()
            // 本次尝试开始前的实体数：失败时据此清掉「这次尝试写盘的东西」
            val attemptMark = entities?.size ?: 0
            try {
                val outcome = extract(chars)
                if (outcome == SevenZipUtils.ExtractOutcome.EXTRACTED) {
                    onAutoPassword(candidate)
                    return outcome
                }
                // 不是「需要密码」而是别的问题（不是压缩包/真损坏）：直接返回，别再试密码
                return outcome
            } catch (_: SevenZipUtils.EncryptedArchiveException) {
                // 这个密码不对：必须先清场再试下一个。
                // 7z 的 AES 不校验密码，错误密码解出的乱码会「正常读完」并被 digestFileToEntity
                // 当成有效内容写盘；不清场的话，乱码文件会和正确解出的文件一起入库。
                entities?.let { list ->
                    if (list.size > attemptMark) {
                        shredEntities(context, list.subList(attemptMark, list.size).toList())
                        while (list.size > attemptMark) {
                            list.removeAt(list.size - 1)
                        }
                    }
                }
                // 最后一个失败时把异常抛给调用方弹密码框
                if (index == candidates.lastIndex) {
                    throw SevenZipUtils.EncryptedArchiveException(archiveName)
                }
            } finally {
                Arrays.fill(chars, '0')
            }
        }
        // 候选列表为空时才会走到这里（调用方在空列表时已单独走「无密码」路径）
        return SevenZipUtils.ExtractOutcome.NOT_AN_ARCHIVE
    }

    /**
     * 一个单元入库成功后，把它占位的账本键置为 IMPORTED。
     *
     * 逐条失败只记日志：账本的作用是避免重复处理同一文件，个别行更新失败最多让对应源文件
     * 在下一轮被重新检查一次（幂等，文件按 UUID 命名，不会重复入库），
     * 不能因这个收尾动作把已入库的结果回报成失败。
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
     * 把一个逻辑单元（普通文件或一整组分卷）写进数据库。
     *
     * ### 为什么入库以「单元」为粒度、而且是逐个的
     * 库里只认已落盘完成的东西：一个 URI 的字节全部写完、条目全部解出，才 upsert。
     * 于是用户在导入过程中就能看到「导进去一个、库里出现一个」，
     * 而不是等到整批结束才一次性冒出来 —— 中途失败一个，其余已完成的也不会白导。
     *
     * 指纹在 [CabinetManager.digestFileToEntity] 写盘那一遍就算好了，
     * 这里写进库的 `contentHash` 已经是最终值，此后完整性校验不会出现
     * 「刚导入的文件指纹对不上」这种中间态。
     *
     * @return true 表示行确实写进库了；false 表示写库失败（调用方负责回滚副本）
     */
    internal suspend fun commitEntities(
        context: Context,
        fileDao: FileDao,
        entities: List<FileEntity>,
    ): Boolean {
        // 提交前先检查取消：一旦进入提交段，就不能再用回滚副本处理取消。
        if (!currentCoroutineContext().isActive || CabinetManager.isTaskCancelled(TASK_STORE)) return false
        return try {
            // 提交阶段不可取消：Room 的挂起写可能在事务已经提交之后才抛 CancellationException，
            // 调用方无法区分「没写进去」和「已经提交」，会把已提交的副本 shred 成幽灵条目。
            // 因此「发布锁 + 数据库提交」整体放进 NonCancellable；发布锁内同时完成正式文件发布
            // 与索引写入，与全量重建的目录列举互斥，不留下中途窗口。
            withContext(NonCancellable) {
                CabinetManager.withPublishLock {
                    fileDao.upsertAll(entities)
                }
            }
            // 预先算好图片感知指纹：只计算、不比对，不触发查重。
            // 放在入库之后：即使预热失败（OOM、解码失败），文件本身也已经可用。
            FingerprintWarmer.warm(context, entities)
            // 每落库一个单元就通知一次列表刷新：界面据此把新文件立刻画出来
            CabinetManager.triggerRefresh()
            true
        } catch (e: CancellationException) {
            // 进入 NonCancellable 提交段后，Room 可能在事务已经提交之后才抛出取消；
            // 此时副本与索引已经落定，必须按已提交处理，绝不能回滚副本。
            PjmLogger.i(TAG, "提交段收到取消，按已提交处理以避免误删副本")
            true
        } catch (e: Exception) {
            PjmLogger.e(TAG, "写库失败（" + entities.size + " 个条目）: " + e.javaClass.simpleName, e)
            false
        }
    }

    /** 分卷集合里的一组成员：按卷序排好的「卷号 → URI」 */
    private class SplitUnit(
        val group: SplitArchiveSet.Group,
        val parts: List<Pair<Int, Uri>>,
        val displayName: String,
    ) {
        /** 首卷那一路负责整组，其余卷的协程直接退出 */
        val leaderUri: Uri get() = parts.first().second
    }

    /** 一整组分卷的入库结果 */
    private class SplitUnitResult(
        val entities: List<FileEntity>,
        val failed: Int,
        val deletableUris: List<Uri>,
    )

    /**
     * 把用户一起选中的分卷压缩包识别成若干整组。
     *
     * 只有**卷号从首卷起连续、末卷在场**的组合才会被分组（见 [SplitArchiveSet.groups]）；
     * 缺卷时一组都拼不出来，此时分组会退化成「每卷按普通文件入库」——
     * 用户选中的文件至少都还在，而不是被这里静默丢掉。
     *
     * @return URI → 所属组。组内每一卷都指向同一个 [SplitUnit]
     */
    private fun planSplitUnits(
        context: Context,
        uris: List<Uri>,
    ): Map<Uri, SplitUnit> {
        if (uris.size < 2) return emptyMap()
        // 名字要一次问全：分组是**跨文件**的判断，逐卷各问一次会拿到不完整的视角
        val names =
            uris.map { uri ->
                runCatching { FileUtils.getFileName(context, uri) }.getOrDefault("")
            }
        if (names.any { it.isEmpty() }) return emptyMap()
        val groups = SplitArchiveSet.groups(names).filter { it.complete }
        if (groups.isEmpty()) return emptyMap()
        val result = HashMap<Uri, SplitUnit>()
        groups.forEach { group ->
            val parts = group.members.mapIndexed { i, member -> group.indexes[i] to uris[member] }
            val display =
                when (group.style) {
                    SplitArchiveSet.Style.NUMERIC_SUFFIX -> group.base
                    SplitArchiveSet.Style.PKZIP_SPAN -> group.base + ".zip"
                    SplitArchiveSet.Style.RAR_PART -> group.base + ".rar"
                }
            val unit = SplitUnit(group = group, parts = parts, displayName = display)
            parts.forEach { (_, uri) -> result[uri] = unit }
        }
        return result
    }

    /**
     * 拼接并解压一整组分卷。
     *
     * 解不开时**不丢文件**：回滚已解出的半成品，再把每一卷按普通文件入库。
     * 这与普通压缩包解压失败的处理口径一致（[R.string.status_archive_failed]）。
     */
    private suspend fun ingestSplitUnit(
        context: Context,
        unit: SplitUnit,
        fileDao: FileDao,
        onStatus: (String) -> Unit,
        onProgress: (Long) -> Unit,
    ): SplitUnitResult {
        val entities = mutableListOf<FileEntity>()
        val failed = AtomicInteger(0)
        val partUris = unit.parts.map { it.second }
        onStatus(context.getString(R.string.status_joining_volumes, unit.displayName))
        val outcome =
            SplitArchiveReader.extract(
                context = context,
                group = unit.group,
                parts = unit.parts,
                onStatus = onStatus,
                onProgress = onProgress,
            ) { entryName, inputStream ->
                processRecursiveStream(
                    context,
                    entryName.substringAfterLast('/'),
                    inputStream,
                    entities,
                    fileDao,
                    onStatus,
                    failed,
                    1,
                )
            }
        if (outcome == SevenZipUtils.ExtractOutcome.EXTRACTED) {
            return SplitUnitResult(entities, failed.get(), partUris)
        }
        shredEntities(context, entities)
        entities.clear()
        if (outcome == SevenZipUtils.ExtractOutcome.FAILED) {
            failed.incrementAndGet()
            onStatus(context.getString(R.string.status_archive_failed, unit.displayName))
        }
        partUris.forEach { partUri ->
            val partName = runCatching { FileUtils.getFileName(context, partUri) }.getOrDefault("volume")
            onStatus(context.getString(R.string.status_ingesting_file, partName))
            context.contentResolver.openInputStream(partUri)?.use { input ->
                processRecursiveStream(
                    context,
                    partName,
                    ProgressInputStream(input) { onProgress(it) },
                    entities,
                    fileDao,
                    onStatus,
                    failed,
                    0,
                )
            }
        }
        return SplitUnitResult(entities, failed.get(), partUris)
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
            // 失败必须计数 + 记日志 + 给可见状态：
            // 只挂 onSuccess 时，容器里单个条目写入失败既不计数也不提示，
            // 10 个条目坏 3 个，界面仍显示全部成功（#57）。
            // 行为与 CabinetManager.extractPjmToCabinet 的 failedEntries 对齐。
            CabinetManager
                .digestFileToEntity(context, name, bis)
                .onSuccess { collectedEntities.add(it) }
                .onFailure { failure ->
                    failedCount.incrementAndGet()
                    PjmLogger.e(TAG, "条目入库失败: " + name + " -> " + failure.message)
                    onStatus(context.getString(R.string.error_processing_failed, name))
                }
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

    /**
     * 进度回调的节流器。
     *
     * 「读游标 → 判断 → 写游标」必须是一个原子步骤：
     * 入库是并发多路（MAX_PARALLEL_TASKS 2~4 路），多条流会同时调 reportProgress。
     * 用两个普通 var 先读后写的话，两个协程都可能通过节流判定，各自回调一次进度。
     * 后果只是进度回调多打几次，但属于数据竞争（#58）。
     *
     * 这里用一把小锁把整段判定包住，锁的粒度极小（只有几个字段的读写），
     * 不会成为并发入库的瓶颈。
     */
    private class ProgressThrottle {
        private val lock = Any()
        private var lastProgress = -1f
        private var lastTime = 0L

        /** 跨过 1% 或距上次超过 500ms 才放行；放行时同步更新游标 */
        fun shouldReport(
            progress: Float,
            now: Long,
        ): Boolean =
            synchronized(lock) {
                val allowed = (progress - lastProgress >= 0.01f) || (now - lastTime > 500)
                if (allowed) {
                    lastProgress = progress
                    lastTime = now
                }
                allowed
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
