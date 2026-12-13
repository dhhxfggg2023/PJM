package com.dhhxfggg.pjm.domain.ai.backup

import android.content.Context
import android.net.Uri
import com.dhhxfggg.pjm.domain.util.PjmLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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

    /** 读一个文本文件；失败时给出可执行的原因 */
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
                if (declared > MAX_BYTES) throw IllegalArgumentException("文件太大（" + declared + " 字节）")

                val input =
                    resolver.openInputStream(uri)
                        ?: throw IllegalArgumentException("读不出来：这个位置没有可读内容")
                input.use {
                    val buffer = ByteArray(64 * 1024)
                    val out = java.io.ByteArrayOutputStream()
                    var total = 0
                    while (true) {
                        val read = it.read(buffer)
                        if (read <= 0) break
                        total += read
                        if (total > MAX_BYTES) throw IllegalArgumentException("文件太大")
                        out.write(buffer, 0, read)
                    }
                    out.toString("UTF-8")
                }
            }.onFailure { PjmLogger.w(TAG, "读取导入文件失败", it as? Exception) }
        }

    /** 写一个文本文件（导出）。覆盖是用户已经确认过的「保存到这里」 */
    suspend fun writeText(
        context: Context,
        uri: Uri,
        text: String,
    ): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val out =
                    context.contentResolver.openOutputStream(uri, "wt")
                        ?: throw IllegalArgumentException("写不进去：这个位置不可写")
                out.use {
                    it.write(text.toByteArray(Charsets.UTF_8))
                    it.flush()
                }
                Unit
            }.onFailure { PjmLogger.w(TAG, "写导出文件失败", it as? Exception) }
        }

    private const val TAG = "AiPackageIo"
}
