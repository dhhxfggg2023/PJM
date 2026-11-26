package com.dhhxfggg.pjm.domain.util

import android.content.Context
import com.dhhxfggg.pjm.MainApplication
import com.dhhxfggg.pjm.data.model.FileEntity
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.ConcurrentHashMap

/**
 * 入库后把指纹预先算好并落盘，不做任何比对或查重。
 *
 * 保存时不自动查重（耗时且打扰），但指纹要提前算好：之后手动执行「清除重复内容」时
 * 即可增量命中，不必把全库图片重新解码一遍。
 *
 * 一次解码产出三份结果（dHash 指纹、32×32 灰度、64 宽验证签名）并全部落盘；
 * 已有完整缓存则跳过，重复入库与重装后的增量开销接近零。
 *
 * 并发限制为 2 路：入库刚结束时解码大图，占满 IO 线程会让列表滑动卡顿。
 */
object FingerprintWarmer {
    private const val TAG = "FingerprintWarmer"

    private val semaphore = Semaphore(2)
    private val inFlight = ConcurrentHashMap.newKeySet<String>()

    /** 异步预热，不阻塞入库流程；单张失败（含 OOM）只记日志，不影响已入库的文件 */
    fun warm(
        context: Context,
        entities: List<FileEntity>,
    ) {
        val images = entities.filter { it.isImage && FileUtils.isImageFile(it.name) }
        if (images.isEmpty()) return
        val appContext = context.applicationContext
        MainApplication.applicationScope.launch {
            images.forEach { entity ->
                if (!inFlight.add(entity.relativePath)) return@forEach
                try {
                    semaphore.withPermit {
                        val cached = ImageFingerprintCache.getFingerprint(appContext, entity)
                        val complete =
                            cached != null &&
                                ImageFingerprintCache.hasGray32(appContext, entity) &&
                                ImageFingerprintCache.hasVerifySignature(appContext, entity)
                        if (!complete) {
                            ImageFingerprintCache.computeBundle(appContext, entity)?.let { bundle ->
                                ImageFingerprintCache.saveBundle(appContext, entity, bundle)
                            }
                        }
                    }
                } catch (e: Throwable) {
                    // 连 OOM 一并挡住：单张图解码失败不得带走整个后台作用域
                    PjmLogger.w(TAG, "指纹预热失败: ${entity.relativePath} (${e.javaClass.simpleName})")
                } finally {
                    inFlight.remove(entity.relativePath)
                }
            }
        }
    }
}
