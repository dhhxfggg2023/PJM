package com.dhhxfggg.pjm.domain.ai.backup

import android.content.Context
import android.net.Uri
import com.dhhxfggg.pjm.domain.util.PjmLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 记忆包 / 知识包的读写：把「一段文本」与「一个用户选的文件」对接起来。
 *
 * ### 为什么要单独一层
 * 几个调用方（导出记忆、导入记忆、导出导入知识）都要做同样三件事：
 * 读之前卡大小上限、读写都放到 IO 线程、异常收敛成一句人话。
 * 各写一份的话，某天补上「上限」只会补在最新写的那一处。
 *
 * ### 为什么必须有读上限
 * 用户选错文件是完全可能的（比如选了一个 200 MB 的视频）。不设上限时
 * 整份内容会被一次性读进内存 —— 低端机上就是一次 OOM 崩溃，
 * 而崩溃点看起来跟 AI 功能毫无关系。
 */
object AiPackageIo {
    /** 读上限 16 MB：知识包按 40 万字/份、两百份算也远到不了这个量 */
    const val MAX_BYTES = 16 * 1024 * 1024

    /**
     * 记忆包/知识包读写的**类型化失败**。
     *
     * 宿主原因（太大、读不出来、写不进去）只描述类别，文案由界面按当前语言取资源
     * （见 `ui/screen/AiPackageErrorText.kt`）；[Technical] 保留外部异常原文供排查。
     */
    sealed interface PackageFailure {
        /** 文件超过 [MAX_BYTES] */
        data object TooLarge : PackageFailure

        /** 文件选择器给的位置没有可读内容 */
        data object Unreadable : PackageFailure

        /** 创建导出缓存目录失败 */
        data object CreateExportDirFailed : PackageFailure

        /** 写入导出文件失败 */
        data object WriteExportFailed : PackageFailure

        /** 读写过程中抛出的外部异常（IO、权限、SAF provider 问题等） */
        data class Technical(
            val detail: String,
        ) : PackageFailure
    }

    /** 读一个文本文件；失败时返回类型化原因（不在此处拼界面文案） */
    suspend fun readText(
        context: Context,
        uri: Uri,
    ): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val resolver = context.contentResolver
                // 有的 provider 不支持问长度，也不该因此失败：下面还会边读边计数
                val declared =
                    runCatching {
                        resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
                    }.getOrDefault(-1L)
                if (declared > MAX_BYTES) throw PackageIoException(PackageFailure.TooLarge)

                val input =
                    resolver.openInputStream(uri)
                        ?: throw PackageIoException(PackageFailure.Unreadable)
                input.use {
                    val buffer = ByteArray(64 * 1024)
                    val out = java.io.ByteArrayOutputStream()
                    var total = 0
                    while (true) {
                        val read = it.read(buffer)
                        if (read <= 0) break
                        total += read
                        if (total > MAX_BYTES) throw PackageIoException(PackageFailure.TooLarge)
                        out.write(buffer, 0, read)
                    }
                    out.toString("UTF-8")
                }
            }.onFailure { PjmLogger.w(TAG, "读取导入文件失败", it as? Exception) }
        }

    /**
     * 写一份导出文件到缓存目录，交给系统分享。
     *
     * ### 为什么不再让用户先选保存位置
     * 导出记忆包 / 知识包的下一步几乎总是「存到网盘、发给自己、传到电脑」。
     * 走 CreateDocument 要求用户先决定一个本地目录，再打开另一个应用去发送，
     * 多一步而且容易存到自己找不到的地方。改成写进缓存后拉起 ACTION_SEND，
     * 系统分享面板里同时有「保存到文件」与各种接收方。
     *
     * ### 文件生命周期
     * 文件留在 cacheDir/ai_exports，**不能**在分享后立刻删：接收方可能还在读。
     * 每次写入时顺手清掉 24 小时前的旧文件，和 pjm_named_share 的回收策略一致。
     */
    suspend fun writeExportFile(
        context: Context,
        fileName: String,
        text: String,
    ): Result<File> =
        withContext(Dispatchers.IO) {
            runCatching {
                val dir = File(context.cacheDir, EXPORT_DIR)
                if (!dir.exists() && !dir.mkdirs()) {
                    throw PackageIoException(PackageFailure.CreateExportDirFailed)
                }
                val now = System.currentTimeMillis()
                dir.listFiles()?.forEach { old ->
                    if (old.isFile && now - old.lastModified() > EXPORT_TTL_MS) old.delete()
                }
                val safeName = fileName.replace(Regex("[^A-Za-z0-9._-]"), "_")
                val target = File(dir, safeName)
                val temp = File(dir, safeName + ".tmp")
                temp.writeText(text, Charsets.UTF_8)
                if (!temp.renameTo(target)) {
                    temp.delete()
                    throw PackageIoException(PackageFailure.WriteExportFailed)
                }
                target
            }.onFailure { PjmLogger.w(TAG, "写导出文件失败", it as? Exception) }
        }

    /** 导出文件名：前缀 + 毫秒级时间戳，同一分钟连续导出也不会互相覆盖 */
    fun exportName(prefix: String): String {
        val format = SimpleDateFormat("yyyyMMdd-HHmmssSSS", Locale.US)
        return prefix + "-" + format.format(Date()) + ".json"
    }

    /**
     * 把 [Result] 里的异常收敛成 [PackageFailure]：
     * 宿主自带的 [PackageIoException] 按类型取；其余外部异常保留 message（不翻译）。
     */
    fun failureOf(error: Throwable): PackageFailure =
        when (error) {
            is PackageIoException -> error.failure
            else -> PackageFailure.Technical(error.message ?: error.javaClass.simpleName)
        }

    private const val TAG = "AiPackageIo"

    /** 导出文件目录：已经在 file_paths.xml 里单独暴露给 FileProvider */
    private const val EXPORT_DIR = "ai_exports"

    /** 导出缓存保留 24 小时：给接收方留足读取时间，又不会无限堆积 */
    private const val EXPORT_TTL_MS = 24L * 60 * 60 * 1000
}

/** AI 包读写内部的类型化异常（不直接展示给用户；由 [AiPackageIo.failureOf] 转成 [AiPackageIo.PackageFailure]） */
internal class PackageIoException(
    val failure: AiPackageIo.PackageFailure,
) : Exception(failure.toString())
