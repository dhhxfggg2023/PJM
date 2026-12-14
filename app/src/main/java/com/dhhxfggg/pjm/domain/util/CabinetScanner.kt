package com.dhhxfggg.pjm.domain.util

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import com.dhhxfggg.pjm.data.db.FileDao
import com.dhhxfggg.pjm.data.model.FileEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import kotlin.math.abs

/**
 * 资源柜健康扫描：完整性检查、精确查重、图片感知查重与内容指纹。
 *
 * 只通过 [CabinetManager] 门面取调度器、缓冲池、取消标志与路径，避免对象间循环初始化。
 */
object CabinetScanner {
    private const val TAG = "CabinetScanner"

    /** MD5 转小写十六进制的查表；逐字节 String.format 较慢，结果等价 */
    private val HEX = "0123456789abcdef".toCharArray()

    /** 回写 contentHash 的批量大小：逐条写入会让数万文件产生同等数量的事务与写锁 */
    private const val HASH_FLUSH_BATCH = 500

    /** 单次 IN 查询的最大 key 数：SQLite 变量上限因版本而异，400 足够保守 */
    private const val QUERY_CHUNK = 400

    /** 完整性校验的键集分页大小：一页实体常驻内存，几百条在「占用可控」与「查询次数」之间取平衡 */
    private const val INTEGRITY_PAGE_SIZE = 400

    /**
     * 视频感知指纹在 `contentHash` 列中的前缀标记。
     *
     * 该列复用两种语义：普通文件存 MD5（32 位十六进制），视频存「时长|宽|高|dHash」感知指纹。
     * 完整性检查必须靠前缀区分二者，否则每次查重之后都会把所有视频误判为已损坏。
     *
     * 声明为 internal 供 [IntegritySweeper] 共用：判定「能否按 MD5 比对」必须用同一常量，
     * 另抄一份字面量迟早会漂移。
     */
    internal const val VIDEO_FP_PREFIX = "fp:"

    /** 是否为感知指纹而非 MD5 */
    private fun isPerceptualFingerprint(hash: String?): Boolean = hash != null && hash.startsWith(VIDEO_FP_PREFIX)

    /**
     * 判断库内已有的 contentHash（MD5）能否直接复用，还是必须重算。
     *
     * 依据只有一条：**文件自入库以来确实没变过**（大小与修改时间都一致）。
     * 少了这道校验，磁盘文件被替换后仍会拿过期哈希去分组，把内容不同的文件判成重复，
     * 而查重结果默认勾选删除，等于直接删用户数据。
     */
    internal fun reusableContentHash(
        entity: FileEntity,
        actualSize: Long,
        actualLastModified: Long,
    ): String? {
        val stored = entity.contentHash ?: return null
        // 历史数据可能把感知指纹挤进了这一列（见 [VIDEO_FP_PREFIX] 的说明）：
        // 那不是 MD5，拿去按字节比对会把健康文件全判成损坏
        if (isPerceptualFingerprint(stored)) return null
        val unchanged = actualSize == entity.size && actualLastModified == entity.lastModified
        return stored.takeIf { unchanged }
    }

    /**
     * 判断视频感知指纹能否复用。
     *
     * 与 [reusableContentHash] 同一套依据（大小与 mtime 都没变才作数）：
     * 视频在磁盘上被换掉后，旧感知指纹会指向另一段内容，
     * 拿它分组会把两个不同视频判成重复并预勾选删除。
     */
    internal fun reusablePerceptualHash(
        entity: FileEntity,
        actualSize: Long,
        actualLastModified: Long,
    ): String? {
        val stored = entity.perceptualHash ?: return null
        val unchanged = actualSize == entity.size && actualLastModified == entity.lastModified
        return stored.takeIf { unchanged }
    }

    /**
     * 完整性检查。
     *
     * @return 固定四个桶，互斥且口径明确：
     *   - `missing`：库里有行、磁盘上没有（文件真的没了）
     *   - `corrupted`：MD5 与库内记录不符（内容损坏）
     *   - `unchecked`：库里有行但没建立 MD5（本轮无从比对，**不等于完好**）
     *   - `orphans`：磁盘上有文件、库里没有对应行（索引缺了它，列表里看不到）
     *
     * `unchecked` 必须单独告知用户：只报告前两项会让「尚未建立指纹」被误读成「全部完整」。
     * `orphans` 同理 —— 它才是「数据库不存在」的那一类，只有重建索引能修。
     *
     * [IntegrityReport.orphans] 只保留前 [IntegrityReport.MAX_ORPHAN_SAMPLES] 条样本，
     * 准确数量始终看 [IntegrityReport.orphanCount]。
     */
    suspend fun checkIntegrity(
        context: Context,
        fileDao: FileDao,
        onProgress: (Float) -> Unit,
    ): IntegrityReport =
        withContext(CabinetManager.PjmDispatchers.IO) {
            // 按「无限大的库」设计：逐分类、按键集分页读，任何时刻只持有一页实体。
            //
            // 原实现虽然写了「逐分类」，却把所有分类都 add 进一个 `all` ——
            // 效果与一次读全库没有区别（数万条实体峰值数十 MB）。
            // 孤儿检测需要一份「库里有哪些路径」的集合：那只是字符串，比带多个字段的
            // 实体小一个量级，且没有分页替代品，所以保留。
            val missing = mutableListOf<FileEntity>()
            val corrupted = mutableListOf<FileEntity>()
            // 没参与比对的记录：contentHash 为 null（MD5 指纹尚未建立）。
            // 它们一个字节都没校验，若被算进「全部完整」，
            // 「系统一切正常」就只代表「剩下的那些文件正常」—— 用户以为查过了，
            // 真损坏时反而毫无提示。这里单独成桶，由界面如实告知未覆盖的范围。
            val unchecked = mutableListOf<FileEntity>()
            val knownPaths = HashSet<String>()
            // 进度需要总量：COUNT 只走索引，不把行读出来
            var total = 0
            CabinetManager.CATEGORIES.forEach { cat ->
                total += runCatching { fileDao.getCountByCategory(cat) }.getOrDefault(0)
            }
            var processed = 0
            // 进度节流：数万文件逐条回调会产生同等数量的 StateFlow 更新与界面重组，
            // 因此只在跨过 1% 或距上次上报 200ms 以上时回调
            var lastProgress = -1f
            var lastReportAt = 0L
            CabinetManager.CATEGORIES.forEach { cat ->
                var afterId = 0L
                while (true) {
                    // 取消必须在这里生效：这是整个校验最耗时的循环（每条都要读文件算 MD5），
                    // 只有两端的 ensureActive() 是不够的 —— 取消请求会在主循环里被完全忽略，
                    // 用户按了取消却要等全库算完才看到「已中止」（进度条一直走）。
                    currentCoroutineContext().ensureActive()
                    val page = fileDao.getFilesByCategoryPage(cat, afterId, INTEGRITY_PAGE_SIZE)
                    if (page.isEmpty()) break
                    for (e in page) {
                        currentCoroutineContext().ensureActive()
                        knownPaths.add(e.relativePath)
                        processed++
                        val progress = if (total > 0) (processed.toFloat() / total).coerceIn(0f, 1f) else 0f
                        val nowMs = System.currentTimeMillis()
                        if (progress - lastProgress >= 0.01f || nowMs - lastReportAt >= 200L) {
                            onProgress(progress)
                            lastProgress = progress
                            lastReportAt = nowMs
                        }
                        val f = CabinetManager.getFileFromEntity(context, e)
                        val hash = e.contentHash
                        // 只对「确定是 MD5」的记录做字节级校验。
                        // 判定规则（null 尚未计算 / fp: 前缀的感知指纹）由 [IntegritySweeper.isHashComparable]
                        // 单独定义，这里直接复用：规则抄成两份迟早会漂移，漂移后「设置页手动检查」
                        // 与「后台抽查」会给出互相矛盾的结论。
                        // 视频**也在**比对范围内：按文件名排除视频会让补建出来的 MD5
                        // 永远用不上，用户点多少次「补建指纹」都收敛不了。
                        val md5Comparable = IntegritySweeper.isHashComparable(hash)
                        when {
                            !f.exists() -> missing.add(e)
                            md5Comparable -> {
                                val actual = calculateHash(f)
                                // null 表示读取失败（瞬时 IO 错误或文件被占用），不代表内容变化；
                                // 直接与已存哈希比较会把健康文件误报为已损坏。
                                // 读失败的这一条同样没有完成比对，计入 unchecked 而不是「已校验」。
                                when {
                                    actual == null -> unchecked.add(e)
                                    actual != hash -> corrupted.add(e)
                                }
                            }
                            else -> unchecked.add(e)
                        }
                    }
                    afterId = page.last().id
                }
            }
            // "unchecked" 与另外两个桶同型（列表），调用方用 size 即得数量，
            // 不需要把返回类型改成别的结构 —— 现有调用方（含测试）按 key 取值的方式保持不变。
            //
            // 第 4 个桶：磁盘上的孤儿文件（有文件、库里没有行）。
            // 这是「数据库里不存在」的那一类问题的**唯一**检测入口：
            // 只遍历库内行永远发现不了从未入索引的文件，而它们恰恰是
            // 「重建索引/找回文件」能真正修好的那一类。代价是每个分类一次 listFiles，
            // 与全量同步一个量级，用户主动点「检查完整性」时才付这个代价。
            val orphans = mutableListOf<FileEntity>()
            var orphanCount = 0
            CabinetManager.CATEGORIES.forEach { cat ->
                currentCoroutineContext().ensureActive()
                val dir = runCatching { CabinetManager.getCategoryDir(context, cat) }.getOrNull() ?: return@forEach
                // 列举失败不能当成「没有孤儿」：那会把真实的不一致静默吞掉。
                // 这里只跳过该分类，其它分类照常检查。
                dir.listFiles()?.forEach { f ->
                    if (!f.isFile || CabinetManager.isTransientFile(f)) return@forEach
                    val rel =
                        runCatching { CabinetManager.getRelativePath(context, f) }.getOrNull()
                            ?: return@forEach
                    if (rel !in knownPaths) {
                        orphanCount++
                        // 用磁盘事实构造一个「占位实体」，只为了把它报给用户：
                        // 它还没有 id（未入库），relativePath 是唯一可靠字段。
                        // 样本有上限：完整数量由 orphanCount 单独记，
                        // 不能让十万级目录把实体对象堆满内存。
                        if (orphans.size < IntegrityReport.MAX_ORPHAN_SAMPLES) {
                            orphans.add(
                                FileEntity(
                                    relativePath = rel,
                                    name = f.name,
                                    size = f.length(),
                                    category = cat,
                                    lastModified = f.lastModified(),
                                    isImage = FileUtils.isImageFile(f.name),
                                    extension = FileUtils.getFileExtension(f.name),
                                    contentHash = null,
                                    importedAt = f.lastModified(),
                                    importedDay = FileEntity.importedDayOf(0L, f.lastModified()),
                                ),
                            )
                        }
                    }
                }
            }
            IntegrityReport(
                missing = missing,
                corrupted = corrupted,
                unchecked = unchecked,
                orphans = orphans,
                orphanCount = orphanCount,
            )
        }

    /**
     * 精确查重：按内容指纹找出字节级完全一致的文件。
     *
     * 分组只依据**本轮亲自核对过**的指纹：
     * 库里存着的哈希可能来自上一轮、来自别的写入方，或对应的内容早已在磁盘上变了。
     * 拿它分组就会把一个独一无二的文件塞进 [DuplicateGroup.recommendedDelete] 的预勾选集 ——
     * 用户在「清理重复」里点一次确认，就删掉了并不重复的文件。
     *
     * 因此每行都要么重算指纹、要么凭「大小与 mtime 都没变」复用库里那份指纹，
     * 两者都成功才算核对通过（见本函数内 verifiedPaths 记录的集合）；
     * 核对失败（文件不在了、读取出错）的那一行不进任何分组。
     */
    suspend fun findDuplicateFiles(
        context: Context,
        fileDao: FileDao,
        onProgress: (Float) -> Unit,
    ): List<DuplicateGroup> =
        withContext(CabinetManager.PjmDispatchers.IO) {
            // 先让 SQL 只聚合出「至少出现两次」的 size / MD5 / 感知指纹，再按这些 key
            // 取回候选实体。旧实现把全库实体读进 allFiles，再建三份计数 map 过滤候选；
            // 数万条时峰值是「全库实体 + 三份 map」，而真正的重复候选通常少得多。
            // 这里仍保留三类候选来源，语义与旧实现一致：
            //  1) 同大小（内容相同必然同大小）；
            //  2) 同 MD5（库里可能存着过期指纹，必须重新核对）；
            //  3) 同感知指纹（覆盖大小不同、重封装过的视频）。
            val duplicateSizes = fileDao.getDuplicateSizes()
            currentCoroutineContext().ensureActive()
            val duplicateHashes = fileDao.getDuplicateContentHashes()
            currentCoroutineContext().ensureActive()
            val duplicatePerceptual = fileDao.getDuplicatePerceptualHashes()
            if (duplicateSizes.isEmpty() && duplicateHashes.isEmpty() && duplicatePerceptual.isEmpty()) {
                return@withContext emptyList()
            }
            val candidateById = LinkedHashMap<Long, FileEntity>()
            duplicateSizes.chunked(QUERY_CHUNK).forEach { chunk ->
                currentCoroutineContext().ensureActive()
                fileDao.getFilesBySizes(chunk).forEach { candidateById[it.id] = it }
            }
            duplicateHashes.chunked(QUERY_CHUNK).forEach { chunk ->
                currentCoroutineContext().ensureActive()
                fileDao.getFilesByContentHashes(chunk).forEach { candidateById[it.id] = it }
            }
            duplicatePerceptual.chunked(QUERY_CHUNK).forEach { chunk ->
                currentCoroutineContext().ensureActive()
                fileDao.getFilesByPerceptualHashes(chunk).forEach { candidateById[it.id] = it }
            }
            val allFiles = candidateById.values.toMutableList()
            // 预先建 path 到下标映射：回写 hash 时 O(1) 定位，
            // 在大库上用 indexOfFirst 会退化成 O(n²)
            val indexByPath = HashMap<String, Int>(allFiles.size * 2)
            allFiles.forEachIndexed { i, e -> indexByPath[e.relativePath] = i }
            // 没有候选就没有任何行需要核对，本轮直接结束：
            // 顺带避开「除以 0 个候选」算出 NaN 进度
            if (allFiles.isEmpty()) return@withContext emptyList()
            // 攒够一批再落库：逐条写入会让数万文件产生同等数量的事务与写锁
            val pendingHashes = ArrayList<FileEntity>()
            // 本轮亲自核对过指纹的行（按 relativePath 记录）。
            // 只有这些行才允许进入末尾的重复分组：库里存着的哈希可能来自上一轮、
            // 来自别的写入方，或对应的内容早已在磁盘上变了。
            val verifiedPaths = HashSet<String>()
            allFiles.forEachIndexed { i, entity ->
                if (CabinetManager.isTaskCancelled(CabinetManager.TASK_DUPLICATES)) throw CancellationException("精确查重已取消")
                onProgress(i.toFloat() / allFiles.size)
                val file = CabinetManager.getFileFromEntity(context, entity)
                // **算哈希之前**先取样一次 size/mtime：这是「算哈希期间文件有没有被改写」的
                // 唯一有效防线。算完之后才取 actualSize、再立刻拿 file.length()
                // 和它比是不行的 —— 两次读的都是同一时刻的状态，永远相等，等于没有防线：
                // 算哈希期间被改写的文件会把「旧内容的哈希 + 新文件的 mtime/size」写死进库，
                // 之后 reusableContentHash 永远判定「文件没变」，拿着过期哈希分组，
                // 而 recommendedDelete 默认勾选除最大者外全部成员，等于重新打通误删路径（#63）。
                val sizeBeforeHash = file.length()
                val mtimeBeforeHash = file.lastModified()
                // 视频使用内容级感知指纹（时长与分辨率、关键帧 dHash）：重封装会让字节级 MD5 不同，
                // 内容相同的视频用 MD5 永远查不出。
                // 指纹必须带 [VIDEO_FP_PREFIX] 前缀与 MD5 区分，否则完整性检查会拿 MD5 与指纹串比对，
                // 把跑过查重的视频全部误报为已损坏。
                val isVideo = FileUtils.isVideoFile(entity.name)
                // 能否复用库里已存的 MD5：大小与修改时间都与索引一致才算「文件没变过」。
                // 复用成功本身就是一次核对 —— 库里那份指纹对应的正是当前磁盘内容，
                // 因此这一行可以进入本轮的重复分组。
                // 判定用**算哈希之前**的那次取样（sizeBeforeHash / mtimeBeforeHash）：
                // 与下面的 changedDuringHash 判定同源，少一次 stat，也不会出现
                // 「取样时还是旧大小、判定时已是新大小」这种自相矛盾的中间状态。
                val reusable = reusableContentHash(entity, sizeBeforeHash, mtimeBeforeHash)
                // MD5 总是要有的：完整性校验、字节级查重都只认这一列。
                // 用感知指纹**覆盖** contentHash 是「永远有文件缺指纹」的总根源：
                // 一次查重就能把视频的 MD5 抹掉，补建指纹再写回来，下一轮查重又抹掉，
                // 谁最后写谁赢，永不收敛。两列必须各存各的：视频也保留 MD5。
                val md5 =
                    if (reusable != null) {
                        // 复用成功：库里那份指纹对应的正是当前磁盘内容，本轮不必重算。
                        reusable
                    } else {
                        // 不能直接 entity.contentHash ?: calculateHash(file)，那样完全不校验文件是否被替换。
                        // 磁盘文件被换掉（迁移恢复、外部写入、全量同步没覆盖到的路径）而索引还留着旧 MD5 时，
                        // 查重会拿过期哈希分组，把两个内容不同的文件判成「字节级完全一致」；
                        // 而 recommendedDelete 默认勾选除最大文件外的全部成员 —— 用户点一下确认就真的删错文件。
                        // 复用条件必须与视频分支一致：大小与修改时间都对得上，才认为文件没变。
                        calculateHash(file)
                    }
                // 视频额外算一份感知指纹，**写进它自己那一列**。
                // 重封装会改变字节内容，内容相同的视频用 MD5 永远查不出，因此视频查重
                // 必须靠感知指纹（时长、分辨率、关键帧 dHash）。它不再覆盖 MD5。
                val perceptual =
                    if (!isVideo) {
                        null
                    } else {
                        val reusableFp = reusablePerceptualHash(entity, sizeBeforeHash, mtimeBeforeHash)
                        // 抽帧开销大：只有文件变过或从未建过指纹才真的抽帧
                        reusableFp ?: calculateVideoFingerprint(file)?.let { VIDEO_FP_PREFIX + it }
                    }
                // 与其余写入点一致走 upsertLocked，避免与全量同步的整库替换竞态；
                // 同时更新内存副本，供下方分组直接使用，省掉第二次全库读取。
                //
                // 回写哈希时必须把「磁盘事实」一并落库（size / lastModified）：
                // 库里这一对值是「库里那份指纹对应的是哪一份磁盘内容」的凭据，必须始终与磁盘一致。
                // 只回写哈希而不同步 size/lastModified，下一次查重的复用条件
                // （大小与 mtime 都对得上）就不成立 —— 于是每轮都把全部嫌疑文件重读一遍算 MD5，
                // 修掉「误删」的代价变成「每次查重都全量重算」，只能等用户手动重建索引才好。
                // 写回前再 stat 一次，确认「算哈希期间文件没被改写」。
                // 少了这道确认，会把「旧内容的哈希 + 新文件的 mtime/size」写死进库 ——
                // 之后 reusableContentHash 永远判定「文件没变」，拿着过期哈希分组，
                // 而 recommendedDelete 默认勾选除最大者外全部成员，等于重新打通误删路径。
                // 发现变化就不写回：本轮分组仍用刚算出的 hash（是正确的），
                // 库里的旧记录留给下一轮重新处理。
                // 算完之后再取一次，与**算之前**的取样比对：两者不同说明文件在算哈希期间被改写，
                // 这次不写回（库里留旧记录，下一轮重新处理）。
                // 发现变化就不写回：本轮分组仍用刚算出的 hash（是正确的）。
                val actualSize = file.length()
                val actualLastModified = file.lastModified()
                val changedDuringHash =
                    actualSize != sizeBeforeHash || actualLastModified != mtimeBeforeHash
                // **只在拿到非空指纹时才回写**。
                // calculateHash / calculateVideoFingerprint 遇到任何 IO 或解析异常都返回 null，
                // 一次瞬时读失败就把库里有效的指纹覆盖成 null，等于永久抹掉完整性指纹：
                // 之后文件真的损坏时也就再也查不出来。null 只表示「这轮没算出来」，
                // 库里的旧值必须原样保留。
                //
                // size/lastModified 同样不能在没有指纹时单独回写：这一对「磁盘事实」
                // 正是判断库里指纹是否仍然对应当前内容的凭据，
                // 只更新 mtime 会让下一轮误以为旧指纹还有效。
                val hashChanged =
                    (md5 != null && md5 != entity.contentHash) ||
                        (perceptual != null && perceptual != entity.perceptualHash)
                val diskFactsChanged = actualSize != entity.size || actualLastModified != entity.lastModified
                val needsWriteback =
                    (md5 != null || perceptual != null) &&
                        !changedDuringHash &&
                        (hashChanged || diskFactsChanged)
                if (needsWriteback) {
                    // 只覆盖本轮真正算出来的那一列，另一列保持库里的原值：
                    // 算 MD5 时读失败（md5 为 null）绝不能把已有的感知指纹一起清掉，反之亦然。
                    val updated =
                        entity.copy(
                            contentHash = md5 ?: entity.contentHash,
                            perceptualHash = perceptual ?: entity.perceptualHash,
                            size = actualSize,
                            lastModified = actualLastModified,
                        )
                    pendingHashes.add(updated)
                    indexByPath[entity.relativePath]?.let { idx -> allFiles[idx] = updated }
                    if (pendingHashes.size >= HASH_FLUSH_BATCH) {
                        flushHashes(fileDao, pendingHashes)
                    }
                }
                // 本轮亲自核对过指纹（算出来或复用成功）且核对期间文件没被改写，
                // 这一行才有资格进入末尾的重复分组。
                if ((md5 != null || perceptual != null) && !changedDuringHash) {
                    verifiedPaths.add(entity.relativePath)
                }
            }
            if (pendingHashes.isNotEmpty()) flushHashes(fileDao, pendingHashes)
            val finalFiles = allFiles
            // 返回分组结构：组内含全部成员（含保留的原图）与建议删除集，
            // 供界面双图对比后由用户自行勾选删除
            val result = mutableListOf<DuplicateGroup>()
            // 只在本轮亲自核对过指纹的行里分组：
            // 库里存着的哈希可能来自上一轮、来自别的写入方，或对应的内容早已在磁盘上变了。
            // 拿它分组就会把一个独一无二的文件塞进 recommendedDelete 的预勾选集 ——
            // 用户在「清理重复」里点一次确认，就删掉了并不重复的文件。
            val verified = finalFiles.filter { it.relativePath in verifiedPaths }
            // ① 字节级重复（MD5 相同）：组内内容逐字节一致，可预勾选删除。
            verified
                .filter { it.contentHash != null }
                .groupBy { it.contentHash }
                .values
                .forEach { group ->
                    if (group.size > 1) {
                        val sorted = group.sortedBy { it.lastModified }
                        result.add(
                            DuplicateGroup(
                                members = sorted,
                                // 字节级完全一致：保留最旧的一份，其余预勾选
                                recommendedDelete = sorted.drop(1).map { it.relativePath }.toSet(),
                            ),
                        )
                    }
                }
            // ② 视频感知重复（感知指纹相同）：一律不预勾选。
            // 视频只比对时长、分辨率与第 1 秒关键帧 dHash，没有图片那样的像素二次验证；
            // 同源重封装能命中，但时长与分辨率相同、首帧相似的不同视频也会被归为一组，
            // 预勾选会诱导误删。
            verified
                .filter { it.perceptualHash != null }
                .groupBy { it.perceptualHash }
                .values
                .forEach { group ->
                    if (group.size > 1) {
                        result.add(
                            DuplicateGroup(
                                members = group.sortedBy { it.lastModified },
                                recommendedDelete = emptySet(),
                            ),
                        )
                    }
                }
            result
        }

    /**
     * 图片感知查重：找出内容相同但分辨率不同的图片，例如原图与聊天软件缩略图。
     *
     * 处理顺序：
     * 1. 指纹增量计算：采样解码得到 64 位 dHash 与原始分辨率，落盘 [ImageFingerprintCache]；
     *    已缓存直接跳过，新增图片只需计算新图
     * 2. 候选对生成：4×16 位分块倒排索引（[DHashIndex]），取代 O(n²) 两两比较；
     *    鸽巢原理保证汉明距离不超过 15 的对必然被枚举到
     * 3. 候选对按「面积差 1.2 倍以上、宽高比差 3% 以内、汉明距离不超过 15、32×32 灰度」逐级过滤，
     *    全部是纯内存运算
     * 4. 候选对流式验证，不物化成候选数组；验证签名按需读盘并走小容量内存缓存，
     *    避免每一对都读多个缓存文件
     * 5. 精确确认由 [ImageFingerprintCache.verifySameContent] 完成（宽高比一致 + 64 宽逐像素亮度差），
     *    像素验证对重采样鲁棒，是主判定
     * 6. Union-Find 连通成组，每组保留分辨率最高的一张
     *
     * @return 重复图片分组，组内含全部成员供对比，recommendedDelete 为默认勾选集
     */
    suspend fun findSimilarImages(
        context: Context,
        fileDao: FileDao,
        onProgress: (Float) -> Unit,
    ): List<DuplicateGroup> =
        withContext(CabinetManager.PjmDispatchers.IO) {
            // 图片查重只关心 images 分类：**只读那一个分类**，不读全库（#66）。
            val images =
                fileDao.getFilesByCategoryOnce(CabinetManager.CAT_IMAGES).filter {
                    FileUtils.isImageFile(it.name)
                }
            if (images.size < 2) return@withContext emptyList()

            // 1) 计算或读取感知数据，已缓存的跳过
            // 三条约束：
            // - 每批 128 张分批处理，避免一次性创建大量协程
            // - 解码走 PjmDispatchers.Decode（3 路），既避免 OOM 也不占满 IO 池，
            //   否则删除等操作会排队
            // - computeBundle 内部捕获 Throwable（含 OOM）并显式 recycle，单图失败不影响整体
            // 指纹、32×32 灰度与 64 宽验证签名都来自同一次解码：分开解码等于把全库多解一遍，
            // 逐对验证时还要重复解码原图。
            data class Fp(
                val entity: FileEntity,
                val fp: ImageFingerprint?,
            )
            val fps = mutableListOf<Fp>()
            var processedTotal = 0
            for (batch in images.chunked(128)) {
                if (CabinetManager.isTaskCancelled(CabinetManager.TASK_DUPLICATES)) throw CancellationException("指纹计算已取消")
                fps +=
                    coroutineScope {
                        batch
                            .map { e ->
                                // 解码统一走 Decode（3 路）而非 IO 池：大图解码内存密集，
                                // 混在 IO 池会同时打满 CPU 与堆，并挤占删除、导入等用户操作
                                async(CabinetManager.PjmDispatchers.Decode) {
                                    val cachedFp = ImageFingerprintCache.getFingerprint(context, e)
                                    // 三项缓存只做存在性探测，不读内容：全库读一遍会产生上百 MB 的无效 IO，
                                    // 内容留到候选对验证阶段按需读取
                                    val cacheComplete =
                                        cachedFp != null &&
                                            ImageFingerprintCache.hasGray32(context, e) &&
                                            ImageFingerprintCache.hasVerifySignature(context, e)
                                    if (cacheComplete) {
                                        // 三项全命中：无需解码，第二次起查重可在秒级完成
                                        Fp(e, cachedFp)
                                    } else {
                                        // 任一缺失：一次解码补齐三项，旧缓存升级也走这条路径
                                        val bundle = ImageFingerprintCache.computeBundle(context, e)
                                        if (bundle != null) {
                                            ImageFingerprintCache.saveBundle(context, e, bundle)
                                            Fp(e, bundle.fingerprint)
                                        } else {
                                            // 解码失败时退回已缓存的部分，单图失败不影响整体
                                            Fp(e, cachedFp)
                                        }
                                    }
                                }
                            }.awaitAll()
                    }
                processedTotal += batch.size
                // 每批更新一次进度
                onProgress(0.6f * (processedTotal.toFloat() / images.size))
            }
            if (fps.size < 2) return@withContext emptyList()
            // 过滤成非空 Pair（entity 与 fingerprint），后续无需非空断言
            val fpList: List<Pair<FileEntity, ImageFingerprint>> =
                fps.mapNotNull { f -> f.fp?.let { f.entity to it } }.filter { it.second.dHash.length == 64 }
            if (fpList.size < 2) return@withContext emptyList()

            // 2) 候选对生成：4×16 位分块倒排索引，取代全量两两比较。
            //
            // 把 64 位 dHash 切成 4 个 16 位块，为每块建「块值到图片下标」的倒排表，
            // 查询时枚举与当前块值汉明距离不超过 3 的键。
            // 鸽巢原理：两张图总距离不超过 15 时，4 个块中必有一块差异不超过 3（否则总差至少 16），
            // 因此索引保证不漏任何距离不超过 15 的候选对，复杂度从 O(n²) 降到约 O(n × 2788)。
            //
            // 两个必须遵守的约束：
            // a. dHash 必须按位模式解析（见 [PerceptualHash.parseBits]），有符号解析溢出成 0L 会让
            //    大约一半图片的哈希塌缩、汉明距离恒为 0，候选对数量爆炸
            // b. 候选对必须流式逐对验证，物化成数组会涨到几百 MB，且每一对都要重读多个缓存文件
            val n = fpList.size
            val hashes = LongArray(n) { PerceptualHash.parseBits(fpList[it].second.dHash) }
            // 宽高比一律取「长边 / 短边」，不取 width / height。
            //
            // 存进指纹的宽高是**旋转前**的 bounds（见 ImageFingerprintCache.decodeSampledWithBounds：
            // dHash 用的是旋转后的 Bitmap，尺寸却来自未旋转的 bounds）。于是一张带 90°
            // 旋转标签的照片与它的缩略图会得到互为倒数的两个比例，被下面那条 3% 的闸门
            // 当成「不可能是同一张图」直接过滤掉 —— 真重复对就这么漏了。
            //
            // 取长边/短边对「转没转」不敏感，且不需要让全库重算指纹：
            // 老条目存的就是同一组数字，只是顺序可能反着。
            val ratios = FloatArray(n) { aspectRatioOf(fpList[it].second.width, fpList[it].second.height) }
            val areas =
                LongArray(n) {
                    val fp = fpList[it].second
                    fp.width.toLong() * fp.height
                }
            // 32×32 灰度按需读取并做小容量缓存：单张约 1KB，全库驻留量可控，
            // 且只有通过汉明、面积与比例过滤的少数候选对才会用到
            // 按访问顺序逐出，而不是「满 4096 就全清」：全清会让紧接着的候选对
            // 重新读同一批缓存文件；在几十万候选对的流式验证里，这个抖动会反复发生。
            val grayCache =
                object : LinkedHashMap<Int, ByteArray>(16, 0.75f, true) {
                    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, ByteArray>?): Boolean = size > 4096
                }

            fun grayOf(index: Int): ByteArray? {
                grayCache[index]?.let { return it }
                val gray = ImageFingerprintCache.getGray32(context, fpList[index].first) ?: return null
                grayCache[index] = gray
                return gray
            }

            val parent = IntArray(n) { it }

            fun find(x: Int): Int {
                var r = x
                while (parent[r] != r) {
                    parent[r] = parent[parent[r]]
                    r = parent[r]
                }
                return r
            }

            fun union(
                a: Int,
                b: Int,
            ) {
                val ra = find(a)
                val rb = find(b)
                if (ra != rb) parent[ra] = rb
            }

            // 验证签名按需读取，最多缓存 512 张（约 2MB），避免每一对候选都读盘
            val sigCache =
                object : LinkedHashMap<Int, ByteArray>(16, 0.75f, true) {
                    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, ByteArray>?): Boolean = size > 512
                }

            fun signatureOf(index: Int): ByteArray? {
                sigCache[index]?.let { return it }
                val sig = ImageFingerprintCache.getVerifySignature(context, fpList[index].first) ?: return null
                sigCache[index] = sig
                return sig
            }

            fun verifyPair(
                i: Int,
                j: Int,
            ): Boolean {
                val s1 = signatureOf(i)
                val s2 = signatureOf(j)
                return if (s1 != null && s2 != null) {
                    ImageFingerprintCache.verifyBySignature(fpList[i].second, s1, fpList[j].second, s2)
                } else {
                    ImageFingerprintCache.verifySameContent(context, fpList[i].first, fpList[j].first)
                }
            }

            var candidatePairs = 0L
            var verified = 0
            onProgress(0.6f)
            DHashIndex(hashes).forEachCandidatePair(
                onImage = { i ->
                    if (CabinetManager.isTaskCancelled(CabinetManager.TASK_DUPLICATES)) {
                        throw CancellationException("图片感知查重已取消")
                    }
                    if (i % 1024 == 0) onProgress(0.6f + 0.2f * i.toFloat() / n)
                },
            ) { i, j ->
                candidatePairs++
                // 索引只保证距离不超过 15 的对必然出现，不保证出现的都满足，这里做精确过滤
                if ((hashes[i] xor hashes[j]).countOneBits() > DHashIndex.MAX_DISTANCE) return@forEachCandidatePair
                // 面积比小于 1.2：属同分辨率或近似分辨率，不构成原图与缩略图的关系
                val areaI = areas[i]
                val areaJ = areas[j]
                val maxArea = maxOf(areaI, areaJ)
                val minArea = minOf(areaI, areaJ)
                if (maxArea < minArea * 1.2f) return@forEachCandidatePair
                // 宽高比差异超过 3%：不可能是同一张图的不同尺寸
                val ri = ratios[i]
                val rj = ratios[j]
                if (abs(ri - rj) / maxOf(ri, rj) > 0.03f) return@forEachCandidatePair
                // 32×32 灰度预筛，纯内存运算即可排除绝大多数干扰对
                val g1 = grayOf(i)
                val g2 = grayOf(j)
                if (g1 != null && g2 != null && !ImageFingerprintCache.gray32Similar(g1, g2)) return@forEachCandidatePair
                if (verifyPair(i, j)) {
                    union(i, j)
                    verified++
                }
            }
            onProgress(0.9f)
            PjmLogger.i(TAG, "图片感知查重：$n 张图，候选对 $candidatePairs，确认重复对 $verified")

            // 4) 分组：组内 2 张以上时保留分辨率最高的，其余标记为建议删除，供界面对比
            val groups = HashMap<Int, MutableList<Pair<FileEntity, ImageFingerprint>>>()
            fpList.forEachIndexed { i, f -> groups.getOrPut(find(i)) { mutableListOf() }.add(f) }
            val result = mutableListOf<DuplicateGroup>()
            groups.values.forEach { g ->
                if (g.size > 1) {
                    val sorted = g.sortedByDescending { it.second.width.toLong() * it.second.height }
                    result.add(
                        DuplicateGroup(
                            members = sorted.map { it.first },
                            recommendedDelete = sorted.drop(1).map { it.first.relativePath }.toSet(),
                        ),
                    )
                }
            }
            onProgress(1f)
            result
        }

    fun calculateHash(file: File): String? {
        try {
            file.inputStream().use { return calculateHash(it) }
        } catch (_: Exception) {
            return null
        }
    }

    /** 把 MD5 摘要字节转成 32 位小写十六进制；入库路径与查重路径共用同一个格式化 */
    internal fun toHex(bytes: ByteArray): String {
        val hex = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            hex.append(HEX[v ushr 4]).append(HEX[v and 0x0F])
        }
        return hex.toString()
    }

    /**
     * 把一批算好的指纹与磁盘事实写回库，然后清空待写列表。
     *
     * 用定向 UPDATE 而不是整行 upsert：查重要跑很久，这段时间里用户可能已经把某些文件删了。
     * 整行 upsert 会把刚删掉的行重新插回去 —— 变成「有行、无文件」的幽灵条目；
     * UPDATE 命中 0 行则什么都不做，正是我们要的语义。也不整行覆盖，
     * 免得把期间改过的 name / importedAt 写回旧值。
     *
     * 同时必须把 size / lastModified 一起写：那一对「磁盘事实」是
     * 「库里这份指纹对应哪份磁盘内容」的凭据，只写指纹会让复用条件永远不成立，
     * 下一轮查重又把全部嫌疑文件重读一遍。
     */
    private suspend fun flushHashes(
        fileDao: FileDao,
        pending: MutableList<FileEntity>,
    ) {
        CabinetManager.withDbWriteLock {
            pending.forEach { e ->
                fileDao.updateHashesAndDiskFacts(
                    relativePath = e.relativePath,
                    contentHash = e.contentHash,
                    perceptualHash = e.perceptualHash,
                    size = e.size,
                    lastModified = e.lastModified,
                )
            }
        }
        pending.clear()
        // 回写的是 size / mtime / 指纹，列表缓存按 TTL 复用旧实体。
        // 不 bump 版本号的话，查重结束后的 TTL 窗口里界面仍显示旧大小，
        // 用户会以为回写没生效，下一次扫盘又按旧事实判断。
        CabinetManager.triggerRefresh()
    }

    /**
     * 计算输入流的 MD5 指纹，供内容级去重比对。
     *
     * 调用方负责关闭流。
     */
    fun calculateHash(input: InputStream): String? {
        val digest = MessageDigest.getInstance("MD5")
        val buf = CabinetManager.acquireBuffer()
        return try {
            var r: Int
            while (input.read(buf).also { r = it } != -1) digest.update(buf, 0, r)
            toHex(digest.digest())
        } catch (_: Exception) {
            null
        } finally {
            CabinetManager.releaseBuffer(buf)
        }
    }

    /**
     * 视频内容级感知指纹，不受重封装影响。
     *
     * MediaMuxer 重封装会改变 moov 时间戳、chunk 布局与元数据，同一源视频每次输出的字节级
     * MD5 都不同，MD5 去重永远检测不到。因此改用内容特征：
     * 时长、分辨率与第 1 秒关键帧的 dHash。同一视频无论封装几次指纹都稳定，不同视频区分度高。
     */
    fun calculateVideoFingerprint(file: File): String? {
        if (!file.exists() || !file.isFile) return null
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION) ?: "0"
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH) ?: "0"
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT) ?: "0"
            val frame =
                retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: retriever.frameAtTime
            val dHash = if (frame != null) dHash64(frame) else "0"
            "$duration|$width|$height|$dHash"
        } catch (_: Exception) {
            null
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
    }

    /** 64 位 dHash：缩放到 9x8 灰度后逐像素比较生成感知哈希，图片与视频指纹共用 */
    internal fun dHash64(bitmap: Bitmap): String =
        try {
            val w = 9
            val h = 8
            val scaled = Bitmap.createScaledBitmap(bitmap, w, h, true)
            try {
                val pixels = IntArray(w * h)
                scaled.getPixels(pixels, 0, w, 0, 0, w, h)
                val gray = IntArray(w * h)
                for (i in pixels.indices) {
                    val p = pixels[i]
                    gray[i] = (((p shr 16) and 0xFF) * 299 + ((p shr 8) and 0xFF) * 587 + (p and 0xFF) * 114) / 1000
                }
                val sb = StringBuilder(64)
                for (y in 0 until h) {
                    for (x in 0 until w - 1) {
                        sb.append(if (gray[y * w + x] >= gray[y * w + x + 1]) '1' else '0')
                    }
                }
                sb.toString()
            } finally {
                // 回收缩放产生的中间 Bitmap，降低批量调用时的 GC 压力
                try {
                    if (scaled != bitmap) scaled.recycle()
                } catch (_: Exception) {
                }
            }
        } catch (_: Exception) {
            "0"
        }
}

/**
 * 宽高比的**方向无关**形式：长边 / 短边。
 *
 * ### 为什么不能直接 width / height
 * 指纹里存的宽高是旋转**前**的 bounds，而 dHash 是旋转**后**算的。
 * 一张带 90° 旋转标签的照片（存 4000×3000）与它的缩略图（存 800×1067）
 * 互为倒数：0.75 vs 1.33，相差 78% —— 查重里那条 3% 的宽高比闸门
 * 会把这对真重复判成「不可能是同一张图」。
 *
 * 取长边/短边之后两者都是 1.33，转没转无所谓；而真正不同的画幅
 * （16:9 与 4:3）仍然分得开。老指纹不用重算：它们存的就是同一组数字，
 * 只是顺序可能反着。
 *
 * @return 至少 1.0；任一维缺失（≤0）时返回 1.0，不产生除零，也不凭空造一个比值
 */
internal fun aspectRatioOf(
    width: Int,
    height: Int,
): Float {
    // 任一维缺失都算「不知道比例」：返回 1.0 而不是除零或一个凭空的比值
    if (width <= 0 || height <= 0) return 1f
    val long = maxOf(width, height)
    val short = minOf(width, height)
    return long.toFloat() / short
}
