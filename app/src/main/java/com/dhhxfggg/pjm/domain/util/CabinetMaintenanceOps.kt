package com.dhhxfggg.pjm.domain.util

import android.content.Context
import android.net.Uri
import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.data.db.FileDao
import com.dhhxfggg.pjm.data.model.FileEntity
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * 资源柜维护操作：容器提取、物理删除、全量重建索引与历史命名/分类迁移。
 *
 * 从 CabinetManager 拆出；共享互斥锁、进度与路径工具仍由 CabinetManager 持有。
 */
internal object CabinetMaintenanceOps {
    private const val TAG = "CabinetManager"

    suspend fun extractPjmToCabinet(
        context: Context,
        entity: FileEntity,
        fileDao: FileDao,
    ) = withContext(CabinetManager.PjmDispatchers.IO) {
        CabinetManager.registerTaskJob(CabinetManager.TASK_EXTRACT, currentCoroutineContext()[kotlinx.coroutines.Job])
        val file = CabinetManager.getFileFromEntity(context, entity)
        // 提取过程必须有可见反馈：否则点击「立即提取」后静默执行，成功与失败都无从感知
        CabinetManager.updateProgress(0.1f, context.getString(R.string.status_extracting, entity.name), taskId = CabinetManager.TASK_EXTRACT)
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
                CabinetManager
                    .digestFileToEntity(context, name, input)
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
                                taskId = CabinetManager.TASK_EXTRACT,
                            )
                        } catch (e: Exception) {
                            // 写库失败时刚生成的明文文件没有索引行，必须清掉，否则成为永久孤儿。
                            runCatching { CabinetManager.shredFile(CabinetManager.getFileFromEntity(context, it)) }
                            failedEntries++
                            lastEntryError = e.message ?: e.javaClass.simpleName
                            PjmLogger.e(TAG, "容器条目写库失败，已清理副本: " + name, e)
                        }
                    }
            }
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            CabinetManager.clearProgress(CabinetManager.TASK_EXTRACT)
            throw cancel
        } catch (e: Exception) {
            failed = true
            PjmLogger.e(TAG, "Extract failed for ${entity.name}", e)
        }
        if (failed || count == 0) {
            CabinetManager.updateProgress(0f, context.getString(R.string.error_extract_failed, entity.name), taskId = CabinetManager.TASK_EXTRACT, isError = true)
        } else if (failedEntries > 0) {
            // 部分条目失败绝不能报「提取完成」：用户必须知道有几个没进来。
            CabinetManager.updateProgress(
                1f,
                context.getString(R.string.status_extract_partial, count, failedEntries),
                taskId = CabinetManager.TASK_EXTRACT,
                isError = true,
            )
            PjmLogger.w(TAG, "容器部分条目未入库: " + count + " 成功 / " + failedEntries + " 失败，最后错误: " + lastEntryError)
        } else {
            CabinetManager.updateProgress(1f, context.getString(R.string.status_extract_complete, count), taskId = CabinetManager.TASK_EXTRACT)
        }
        delay(1500)
        CabinetManager.clearProgress(CabinetManager.TASK_EXTRACT)
        CabinetManager.triggerRefresh()
    }

    suspend fun deleteFile(
        context: Context,
        relativePath: String,
        fileDao: FileDao,
    ) = withContext(CabinetManager.PjmDispatchers.IO) {
        CabinetManager.mutex.withLock {
            // 顺序固定为「先删物理文件，成功后再删缓存与索引」：
            // 先删数据库行时，物理删除失败的明文会永久留在 pjm_vault，且不再被任何界面或扫描看到
            val target = File(File(context.filesDir, CabinetPaths.CABINET_ROOT), relativePath)
            if (!CabinetManager.shredFile(target)) {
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
            // 数据库变更必须与写入路径共用同一把锁：只拿 CabinetManager.mutex 时，导入、打包与查重回写走的
            // dbWriteMutex 与之互不排斥，查重那批「删除前算出的 upsert」会把刚删掉的行插回去，
            // 产生「有行、无文件」的幽灵条目
            CabinetManager.withDbWriteLock { fileDao.deleteByRelativePath(relativePath) }
            CabinetManager.triggerRefresh()
        }
    }

    suspend fun deleteFiles(
        context: Context,
        relativePaths: List<String>,
        fileDao: FileDao,
    ) = withContext(CabinetManager.PjmDispatchers.IO) {
        if (relativePaths.isEmpty()) return@withContext
        CabinetManager.mutex.withLock {
            val root = File(context.filesDir, CabinetPaths.CABINET_ROOT)
            val failedPaths = mutableListOf<String>()
            relativePaths.forEach { relPath ->
                // 同 deleteFile：物理删除失败的文件保留索引与缓存，
                // 避免界面已删除、明文仍在磁盘的隐私问题与空间泄漏
                if (!CabinetManager.shredFile(File(root, relPath))) {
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
            if (deletedPaths.isNotEmpty()) CabinetManager.withDbWriteLock { fileDao.deleteByRelativePaths(deletedPaths) }
            if (failedPaths.isNotEmpty()) notifyDeleteFailure(context, failedPaths.size)
            CabinetManager.triggerRefresh()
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
    ) = withContext(CabinetManager.PjmDispatchers.IO) {
        CabinetManager.mutex.withLock {
            // 按分类收集文件，后续逐分类取旧行、逐分类生成实体，
            // 避免一次性把全库旧行读进内存
            val filesByCategory = LinkedHashMap<String, MutableList<File>>()
            // 跳过容器写入残留的临时文件（`*.tmp_*`）：它们与正式容器同目录，进程被杀时不会被清理，
            // 而 getFileExtension 会把 `X.pjm.1.tmp_123` 判成 "pjm"，半成品容器就会被当成正式资产索引
            var listingFailed = false
            CabinetManager.CATEGORIES.forEach { cat ->
                val files = CabinetManager.getCategoryDir(context, cat).listFiles()
                if (files == null) {
                    // listFiles() 返回 null 表示目录不可读或 IO 失败，不能当成空目录处理
                    listingFailed = true
                    return@forEach
                }
                // 列举成功的空目录也要进 map：该分类会被替换成 0 行，清掉已不存在文件的残留索引；
                // 列举失败而未进入 map 的分类则完全不动
                val categoryFiles = filesByCategory.getOrPut(cat) { mutableListOf() }
                files.filter { it.isFile && !CabinetManager.isTransientFile(it) }.forEach { f -> categoryFiles.add(f) }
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
                    val relativePath = CabinetManager.getRelativePath(context, f)
                    val size = f.length()
                    // lastModified 只有这一个含义：磁盘上文件的真实 mtime。
                    // 入库路径（CabinetManager.digestFileToEntity）写的也是它，两处必须同义，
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
            CabinetManager.withDbWriteLock {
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
        withContext(CabinetManager.PjmDispatchers.IO) {
            CabinetManager.mutex.withLock {
                val root = File(context.filesDir, CabinetPaths.CABINET_ROOT)
                // 收集所有含 .pjm 的文件（X.pjm 与 X.pjm.N）；非容器由 CabinetManager.legacyToCanonicalName 原样返回而被跳过
                // 遍历失败**不能**当成「没有需要迁移的文件」：
                // getOrDefault(emptyList()) 会把异常吞掉、返回 0，
                // 调用方随即写下 migration_done —— 迁移永久不再重试（#35）。
                // 失败必须上抛，让调用方不写迁移标志，下次启动重试。
                val containers =
                    runCatching {
                        root.walkTopDown().filter { it.isFile && it.name.contains(".pjm") && !CabinetManager.isTransientFile(it) }.toList()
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
                    val canonicalName = CabinetManager.legacyToCanonicalName(legacyName) ?: return@forEach
                    if (canonicalName == legacyName) return@forEach // 已是规范命名
                    val target = File(dir, canonicalName)
                    if (target.exists()) {
                        PjmLogger.w(TAG, "命名迁移跳过（目标已存在，避免覆盖）: $legacyName -> $canonicalName")
                        return@forEach
                    }
                    val oldRel = CabinetManager.getRelativePath(context, file)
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
                                CabinetManager.getRelativePath(context, target),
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
                    CabinetManager.triggerRefresh()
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
        withContext(CabinetManager.PjmDispatchers.IO) {
            CabinetManager.mutex.withLock {
                val fromDir = CabinetPaths.getCategoryDir(context, fromCategory)
                val toDir = CabinetPaths.getCategoryDir(context, toCategory)
                // 列举失败**不能**当成「没有候选文件」：
                // 用 .orEmpty() 会吞掉异常，迁移标志照样置位，
                // 这次迁移就永久失效了（#36）。失败必须上抛。
                val candidates =
                    runCatching { fromDir.listFiles()?.filter { it.isFile && !CabinetManager.isTransientFile(it) } }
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
                    // 走 CabinetManager.withDbWriteLock 并调用**单事务**的 renameRelativePathAndCategory：
                    // 直接调 DAO 会绕过全库写锁（与 replaceCategories 等并发），
                    // 而「改路径」与「改分类」拆成两次事务时，进程在中间被杀会留下
                    // 「文件已搬到新目录、索引仍指向旧目录」—— 文件从所有列表消失。
                    val updatedRows =
                        CabinetManager.withDbWriteLock {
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
                if (moved > 0) CabinetManager.triggerRefresh()
                moved
            }
        }
}
