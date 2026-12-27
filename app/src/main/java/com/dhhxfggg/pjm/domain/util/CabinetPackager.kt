package com.dhhxfggg.pjm.domain.util

import android.content.Context
import android.net.Uri
import com.dhhxfggg.pjm.data.db.FileDao
import com.dhhxfggg.pjm.data.model.FileEntity
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 容器打包与分卷导出。
 *
 * 依赖 [CabinetPaths] 的路径工具与 [CabinetManager] 的任务信号，不直接持有磁盘布局知识。
 */
object CabinetPackager {
    private const val TAG = "CabinetPackager"

    /**
     * 单卷体积上限（MB），固定为 1GB。
     *
     * 分卷按文件边界切分，不对单个文件做拆分；容量不再向用户开放配置。
     */
    private const val VOLUME_SIZE_MB = 1024L

    /**
     * 把一组 URI 按体积切分打包并入库，用于合并产物导出等场景。
     *
     * @param volumeSizeMb 单卷体积上限（MB），默认取生产值 [VOLUME_SIZE_MB]；
     *        保留该参数只为单测能用小体积触发多卷，界面不可配置
     * @return 生成的分卷数量
     */
    suspend fun packUrisWithSplitting(
        context: Context,
        uris: List<Uri>,
        category: String,
        baseName: String,
        fileDao: FileDao,
        onProgress: (Float) -> Unit,
        volumeSizeMb: Long = VOLUME_SIZE_MB,
    ): Result<Int> =
        withContext(CabinetManager.PjmDispatchers.IO) {
            runCatching {
                // 空输入必须与 packUrisSingle 一样报错（#27）：
                // 直接返回 0（生成 0 卷）而 packUrisSingle 抛异常，
                // 会让同一非法输入出现两种行为，调用方无从判断是「成功但没内容」还是「失败」。
                if (uris.isEmpty()) throw IllegalArgumentException("Empty input")
                val volumeSize = volumeSizeMb * 1024 * 1024
                // 只取 (uri, size)：显示名由容器内部按 uri 解析，此处再查会为每个 uri 多跑一次 DISPLAY_NAME
                val infos = uris.map { it to FileUtils.getFileSize(context, it) }
                val totalSize = infos.sumOf { it.second }.coerceAtLeast(1L)

                // 贪心分组：按文件边界累加，尽量接近上限但不超出；单文件超限时独占一卷
                val groups = mutableListOf<MutableList<Pair<Uri, Long>>>()
                var current = mutableListOf<Pair<Uri, Long>>()
                var currentSize = 0L
                for (info in infos) {
                    if (current.isNotEmpty() && currentSize + info.second > volumeSize) {
                        groups.add(current)
                        current = mutableListOf()
                        currentSize = 0L
                    }
                    current.add(info)
                    currentSize += info.second
                }
                if (current.isNotEmpty()) groups.add(current)

                var processed = 0L
                // 已创建（且可能已入库）的分卷必须在失败时回滚：
                // 缺卷的半套加密包比彻底失败更危险
                val created = mutableListOf<Pair<File, String>>()
                try {
                    groups.forEachIndexed { idx, group ->
                        // 每个分卷都是独立完整的容器（magic + 完整 ZIP，XOR 从 0 开始），可单独解密
                        val volumeFile = File(CabinetPaths.getCategoryDir(context, category), "$baseName.pjm.${idx + 1}")
                        val relativePath = CabinetPaths.getRelativePath(context, volumeFile)
                        // 先登记再写入：中途异常时也能把这个半截文件删掉
                        created.add(volumeFile to relativePath)
                        val groupSize = group.sumOf { it.second }.coerceAtLeast(1L)
                        // encryptUris 把 IO 失败、空间不足与重名条目都收敛为 Result.failure 返回，
                        // 必须 getOrThrow：丢弃返回值会在容器未生成时插入 size=0 的索引行，
                        // 外层回滚也不再触发，界面仍显示已生成 N 卷。
                        CryptoUtils
                            .encryptUris(
                                context = context,
                                inputUris = group.map { it.first },
                                outputPath = volumeFile.absolutePath,
                                isCancelled = { CabinetManager.isTaskCancelled(CabinetManager.TASK_ENCRYPT) },
                            ) { p ->
                                // 加密写入动作占链路 0–88%；只有所有卷都写完才填满该段
                                onProgress((ProgressChains.ENCRYPT.first() * ((processed + p * groupSize) / totalSize)).coerceIn(0f, 1f))
                            }.getOrThrow()
                        // 二次校验：容器必须存在且非空，否则同样按失败回滚
                        if (!volumeFile.isFile || volumeFile.length() <= 0L) {
                            throw java.io.IOException("容器未生成或为空: " + volumeFile.name)
                        }
                        // 立即入库，保证加密包在文件柜中即可见、可分享
                        // 三个时间字段共用一次取值：分多次调用 currentTimeMillis 时若跨过午夜，
                        // importedAt 与 importedDay 会被算到不同日期
                        val now = System.currentTimeMillis()
                        fileDao.upsertLocked(
                            FileEntity(
                                relativePath = relativePath,
                                name = volumeFile.name,
                                size = volumeFile.length(),
                                category = category,
                                // lastModified 只有一个含义：磁盘上这个文件的真实 mtime。
                                // 写导入时间会让「重建索引」把这一列改写成真实 mtime，缓存键随之漂移。
                                lastModified = volumeFile.lastModified(),
                                isImage = false,
                                extension = "pjm",
                                contentHash = null,
                                importedAt = now,
                                importedDay = FileEntity.importedDayOf(now, now),
                            ),
                        )
                        processed += groupSize
                    }
                } catch (t: Throwable) {
                    if (created.isNotEmpty()) {
                        created.forEach { (file, relativePath) ->
                            runCatching { CabinetManager.shredFile(file) }
                            runCatching { fileDao.deleteByRelativePath(relativePath) }
                        }
                        // 带上异常对象（#28）：失败原因（磁盘满 / 权限）不能丢，
                        // 只记一句「已回滚」的话根本无从排查
                        PjmLogger.w(TAG, "分卷导出失败，已回滚 ${created.size} 个已生成分卷", t as? Exception)
                    }
                    throw t
                }
                // 所有卷加密、校验、写索引均已完成，加密写入段填满
                onProgress(ProgressChains.ENCRYPT.first())
                CabinetManager.triggerRefresh()
                // 刷新收尾动作进行中；整条链路的 100% 由调用方（CabinetService / RandomPickController）在返回成功后给出
                onProgress(0.94f)
                groups.size
            }
        }

    /**
     * 把一组 URI 打包成单个容器（不分卷），存入指定分类并入库。
     *
     * 命名统一为 `X.pjm.1`，与分卷导出保持一致。
     *
     * @return 生成的容器文件
     */
    suspend fun packUrisSingle(
        context: Context,
        uris: List<Uri>,
        category: String,
        baseName: String,
        fileDao: FileDao,
        onProgress: (Float) -> Unit = {},
    ): Result<File> =
        withContext(CabinetManager.PjmDispatchers.IO) {
            runCatching {
                if (uris.isEmpty()) throw Exception("Empty input")
                val volumeFile = File(CabinetPaths.getCategoryDir(context, category), "$baseName.pjm.1")
                // 同 packUrisWithSplitting：失败必须上抛，否则会在容器不存在时留下幽灵索引
                CryptoUtils
                    .encryptUris(
                        context = context,
                        inputUris = uris,
                        outputPath = volumeFile.absolutePath,
                        onProgress = { p -> onProgress(ProgressChains.ENCRYPT.first() * p.coerceIn(0f, 1f)) },
                    ).getOrThrow()
                if (!volumeFile.isFile || volumeFile.length() <= 0L) {
                    throw java.io.IOException("容器未生成或为空: " + volumeFile.name)
                }
                // 立即入库，保证文件柜中即可见、可分享
                // 三个时间字段共用一次取值：分多次调用 currentTimeMillis 时若跨过午夜，
                // importedAt 与 importedDay 会被算到不同日期
                val now = System.currentTimeMillis()
                try {
                    fileDao.upsertLocked(
                        FileEntity(
                            relativePath = CabinetPaths.getRelativePath(context, volumeFile),
                            name = volumeFile.name,
                            size = volumeFile.length(),
                            category = category,
                            // lastModified 只有一个含义：磁盘上这个文件的真实 mtime。
                            // 写导入时间会让「重建索引」把这一列改写成真实 mtime，缓存键随之漂移。
                            lastModified = volumeFile.lastModified(),
                            isImage = false,
                            extension = "pjm",
                            contentHash = null,
                            importedAt = now,
                            importedDay = FileEntity.importedDayOf(now, now),
                        ),
                    )
                } catch (t: Throwable) {
                    // 写库失败：刚生成的容器没有索引行，必须删除，否则成为磁盘孤儿。
                    runCatching { CabinetManager.shredFile(volumeFile) }
                    throw t
                }
                onProgress(ProgressChains.ENCRYPT.first())
                CabinetManager.triggerRefresh()
                onProgress(0.94f)
                volumeFile
            }
        }
}
