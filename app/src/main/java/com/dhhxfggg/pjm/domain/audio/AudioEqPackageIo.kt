package com.dhhxfggg.pjm.domain.audio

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
 * 音效设置包的读写：把 [AudioEqExport] 与用户选中的文件/系统分享对接。
 *
 * 与 AI 记忆包一致：读前卡大小上限（512 KB 足够 40 条预设）、读写都在 IO 线程、
 * 失败收敛成可执行原因。导出写到 cacheDir/audio_exports（FileProvider 暴露），
 * 保留 24 小时后随手清理旧文件，因为接收方可能还在读。
 */
object AudioEqPackageIo {
    private const val TAG = "AudioEqPackageIo"
    private const val EXPORT_DIR = "audio_exports"
    private const val EXPORT_TTL_MS = 24L * 60 * 60 * 1000

    /** 导出一份音效设置到缓存目录，返回可分享的文件。 */
    suspend fun writeExportFile(
        context: Context,
        payload: AudioEqExport,
    ): Result<File> =
        withContext(Dispatchers.IO) {
            runCatching {
                val text = AudioEqExport.encode(payload)
                val dir = File(context.cacheDir, EXPORT_DIR)
                if (!dir.exists() && !dir.mkdirs()) throw IllegalStateException("无法创建导出目录")
                val now = System.currentTimeMillis()
                dir.listFiles()?.forEach { old ->
                    if (old.isFile && now - old.lastModified() > EXPORT_TTL_MS) old.delete()
                }
                val fileName = "pjm-audio-eq-" + SimpleDateFormat("yyyyMMdd-HHmmssSSS", Locale.US).format(Date()) + ".json"
                val target = File(dir, fileName)
                val temp = File(dir, fileName + ".tmp")
                temp.writeText(text, Charsets.UTF_8)
                if (!temp.renameTo(target)) {
                    temp.delete()
                    throw IllegalStateException("无法写入导出文件")
                }
                target
            }.onFailure { PjmLogger.w(TAG, "写音效导出文件失败: ${it.message}") }
        }

    /** 从用户选中的文档读取原始文本；超过上限或读取失败返回带原因的失败结果。 */
    suspend fun readText(
        context: Context,
        uri: Uri,
    ): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val resolver = context.contentResolver
                val declared = runCatching { resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L }.getOrDefault(-1L)
                if (declared > AudioEqExport.MAX_TEXT_BYTES) throw IllegalArgumentException("TOO_LARGE")
                val input = resolver.openInputStream(uri) ?: throw IllegalArgumentException("无法读取所选文件")
                input.use { stream ->
                    val buffer = ByteArray(8 * 1024)
                    val out = java.io.ByteArrayOutputStream()
                    var total = 0
                    while (true) {
                        val read = stream.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > AudioEqExport.MAX_TEXT_BYTES) throw IllegalArgumentException("TOO_LARGE")
                        out.write(buffer, 0, read)
                    }
                    out.toString("UTF-8")
                }
            }.onFailure { PjmLogger.w(TAG, "读取音效设置文件失败: ${it.message}") }
        }
}
