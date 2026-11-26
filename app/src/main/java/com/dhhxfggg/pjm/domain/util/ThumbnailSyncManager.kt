package com.dhhxfggg.pjm.domain.util

import android.content.Context
import com.dhhxfggg.pjm.MainApplication
import com.dhhxfggg.pjm.data.db.FileDao
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 后台补齐缩略图。
 *
 * 1. 启动后自动生成缺失的视频缩略图并落盘，已有缓存不重复生成。
 * 2. 仅在 [VaultManager.isOperationActive] 为 false 时运行，让位于导入、删除、扫描等用户操作，
 *    被抢占时等下一轮。
 * 3. 每轮对齐：库内缺缩略图的生成，磁盘上源文件已删或不在库中的孤儿缩略图清理。
 * 4. 库变化（[VaultManager.refreshSignal]）后带防抖重新调度。
 */
@Singleton
class ThumbnailSyncManager
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val fileDao: FileDao,
    ) {
        private var syncJob: Job? = null

        /** 上次清扫孤儿指纹的时间；构建全量图片集合代价高，需要限频 */
        private var lastFingerprintSweepAt = 0L

        private companion object {
            const val FINGERPRINT_SWEEP_INTERVAL_MS = 30L * 60 * 1000
        }

        /** 解码并发限制（避免与浏览列表解码抢 IO） */
        private val decodeSemaphore = Semaphore(3)

        /** 每批生成数量；分批执行以便及时让位，避免长时间独占 IO */
        private val BATCH_SIZE = 40

        init {
            // 库变化后重新调度；refreshSignal 高频触发时由防抖合并
            MainApplication.applicationScope.launch {
                VaultManager.refreshSignal.collect {
                    scheduleSync(initialDelayMs = 2500)
                }
            }
        }

        /**
         * 调度一轮缩略图对齐；已有任务进行中时忽略本次调用。
         *
         * @param initialDelayMs 启动延迟，冷启动时让位首屏加载
         */
        fun scheduleSync(initialDelayMs: Long = 2000) {
            if (syncJob?.isActive == true) return
            syncJob =
                MainApplication.applicationScope.launch {
                    delay(initialDelayMs)
                    // 有其他任务进行中时等待让位，不抢占进度提示
                    while (isActive && VaultManager.isOperationActive) delay(10_000)
                    while (isActive) {
                        if (VaultManager.isOperationActive) {
                            delay(10_000)
                            continue
                        }
                        val more = syncOnce()
                        if (!more) break
                        delay(1500)
                    }
                }
        }

        /**
         * 执行一轮对齐：先清理孤儿缩略图，再生成缺失缩略图。
         *
         * @return true 表示仍有未生成项，需要下一轮继续；false 表示已对齐
         */
        private suspend fun syncOnce(): Boolean {
            if (VaultManager.isOperationActive) return false

            // 缩略图只对视频有意义：图片由 Coil 直接解码并走它自己的磁盘缓存，
            // ThumbnailCache 生成的图片缩略图没有读取方。逐条 stat 全库与生成图片缩略图都是纯 IO 浪费。
            val videos =
                try {
                    fileDao.getFilesByCategoryOnce(VaultManager.CAT_VIDEOS) +
                        fileDao.getFilesByCategoryOnce(VaultManager.CAT_BILI_VIDEOS)
                } catch (_: Exception) {
                    return false
                }

            // 1) 清理孤儿缩略图：白名单只含视频对应的文件名
            try {
                val validNames = videos.map { ThumbnailCache.thumbName(it) }.toHashSet()
                ThumbnailCache.thumbDir(context).listFiles()?.forEach { f ->
                    // 跳过正在写入的临时文件（<name>.<uuid>.tmp）：并发生成时删除它会让本次写入失败
                    if (f.name.endsWith(".tmp")) return@forEach
                    if (f.name !in validNames) {
                        try {
                            f.delete()
                        } catch (_: Exception) {
                        }
                    }
                }
            } catch (_: Exception) {
            }

            // 1b) 清理孤儿感知指纹：需遍历全部图片构建路径集合，半小时最多执行一次
            val now = System.currentTimeMillis()
            if (now - lastFingerprintSweepAt > FINGERPRINT_SWEEP_INTERVAL_MS) {
                lastFingerprintSweepAt = now
                try {
                    val images = fileDao.getFilesByCategoryOnce(VaultManager.CAT_IMAGES)
                    // 图片集合为空时也必须执行清扫：否则分类被清空或整体改类后，指纹目录再不会被扫到，
                    // .g32/.g64 会永久泄漏（数万张图可达上百 MB）。空集合意味着白名单为空，应清空目录。
                    val validNames = HashSet<String>(images.size * 2)
                    images.forEach { validNames.addAll(ImageFingerprintCache.fingerprintFileNames(it)) }
                    ImageFingerprintCache.fingerprintDir(context).listFiles()?.forEach { f ->
                        // 原子写的临时文件不在白名单中，但属于在写文件，不能当孤儿删除
                        if (f.name.endsWith(".tmp")) return@forEach
                        if (f.name !in validNames) {
                            try {
                                f.delete()
                            } catch (_: Exception) {
                            }
                        }
                    }
                } catch (_: Exception) {
                }
            }

            // 2) 只处理缺缩略图的视频，数量在几十到一千量级
            val missing = videos.filter { !ThumbnailCache.hasThumbnail(context, it) }
            if (missing.isEmpty()) return false

            // 3) 分批生成；期间用户操作抢占时让位，下一轮继续
            val batch = missing.take(BATCH_SIZE)
            batch.forEach { entity ->
                if (VaultManager.isOperationActive) return true
                decodeSemaphore.withPermit {
                    withContext(Dispatchers.IO) {
                        try {
                            ThumbnailCache.generateVideoThumbnail(context, entity)
                        } catch (_: Exception) {
                        }
                    }
                }
            }
            return missing.size > BATCH_SIZE
        }
    }
