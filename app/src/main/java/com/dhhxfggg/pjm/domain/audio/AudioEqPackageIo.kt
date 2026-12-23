package com.dhhxfggg.pjm.domain.audio

import android.content.Context
import android.net.Uri
import com.dhhxfggg.pjm.domain.util.PjmLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 音效设置包读写失败的**类型化原因**。
 *
 * 领域层不持有界面文案：这里只说明哪一步失败、带什么技术细节，
 * 用户可见的说明由界面层按当前语言从字符串资源取
 * （见 `ui/screen/EqualizerTuningSection.kt` 的 `EqIoFailureTemplates` / `exportFailureTitle` / `importFailureTitle`）。
 */
sealed interface AudioEqIoFailure {
    /** 文件超过 [AudioEqExport.MAX_TEXT_BYTES] 上限（读前声明大小或读到中途超限） */
    data object TooLarge : AudioEqIoFailure

    /** 无法创建导出目录 */
    data object CreateDir : AudioEqIoFailure

    /** 无法写入导出文件（写入或原子重命名失败） */
    data object WriteFile : AudioEqIoFailure

    /** 无法打开或读取所选文件 */
    data object ReadFailed : AudioEqIoFailure

    /** 未归类的意外失败；[detail] 是底层技术信息（异常 message 或类名），不翻译 */
    data class Unknown(
        val detail: String?,
    ) : AudioEqIoFailure

    /** 日志/诊断用的技术摘要（英文、不是用户文案） */
    fun technicalSummary(): String =
        when (this) {
            TooLarge -> "file exceeds size limit"
            CreateDir -> "cannot create export directory"
            WriteFile -> "cannot write export file"
            ReadFailed -> "cannot read selected file"
            is Unknown -> detail?.takeIf { it.isNotBlank() } ?: "unknown I/O error"
        }
}

/** [AudioEqPackageIo] 的类型化失败载体：`Result` 的异常位只放它，界面按 [failure] 映射文案。 */
class AudioEqIoException(
    val failure: AudioEqIoFailure,
    cause: Throwable? = null,
) : Exception(failure.technicalSummary(), cause)

/**
 * 音效设置包的读写：把 [AudioEqExport] 与用户选中的文件/系统分享对接。
 *
 * 与 AI 记忆包一致：读前卡大小上限（512 KB 足够 40 条预设）、读写都在 IO 线程、
 * 失败收敛成类型化原因（[AudioEqIoException]）。导出写到 cacheDir/audio_exports
 * （FileProvider 暴露），保留 24 小时后随手清理旧文件，因为接收方可能还在读。
 */
object AudioEqPackageIo {
    private const val TAG = "AudioEqPackageIo"
    private const val EXPORT_DIR = "audio_exports"
    private const val EXPORT_TTL_MS = 24L * 60 * 60 * 1000

    /** 导出一份音效设置到缓存目录，返回可分享的文件；失败时异常位是 [AudioEqIoException]。 */
    suspend fun writeExportFile(
        context: Context,
        payload: AudioEqExport,
    ): Result<File> =
        withContext(Dispatchers.IO) {
            runCatching { writeExportFileOnIo(context, payload) }
                .onFailure { PjmLogger.w(TAG, "写音效导出文件失败: ${it.message}", it) }
        }

    /** 从用户选中的文档读取原始文本；过大/失败的类型化原因见 [AudioEqIoFailure]。 */
    suspend fun readText(
        context: Context,
        uri: Uri,
    ): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching { readTextOnIo(context, uri) }
                .onFailure { PjmLogger.w(TAG, "读取音效设置文件失败: ${it.message}", it) }
        }

    /** 读一次 `openAssetFileDescriptor` 的声明长度；不支持/失败时按 -1（未知）处理，交给后续有界读取兜底。 */
    internal fun declaredBytes(probe: () -> Long?): Long = runCatching { probe() ?: -1L }.getOrDefault(-1L)

    /** 读前/读中统一的超限判定（纯逻辑，便于不依赖真实 ContentProvider 做边界测试）。 */
    internal fun exceedsLimit(bytes: Long): Boolean = bytes > AudioEqExport.MAX_TEXT_BYTES

    /** 有界读取：超过上限立即抛 [AudioEqIoFailure.TooLarge]，不会把超大文件整个读进内存。 */
    internal fun readBounded(input: InputStream): String {
        val out = ByteArrayOutputStream()
        try {
            input.use { stream ->
                val buffer = ByteArray(8 * 1024)
                var total = 0L
                while (true) {
                    val read = stream.read(buffer)
                    if (read < 0) break
                    total += read
                    if (exceedsLimit(total)) throw AudioEqIoException(AudioEqIoFailure.TooLarge)
                    out.write(buffer, 0, read)
                }
            }
        } catch (e: AudioEqIoException) {
            throw e
        } catch (e: IOException) {
            throw AudioEqIoException(AudioEqIoFailure.ReadFailed, e)
        } catch (e: Exception) {
            throw AudioEqIoException(AudioEqIoFailure.Unknown(e.technicalDetail()), e)
        }
        return out.toString("UTF-8")
    }

    /**
     * 写入导出目录并原子改名。
     *
     * @param prepareDir 确保导出目录存在；返回 false 表示无法创建（[AudioEqIoFailure.CreateDir]）
     * @param nameSuffix 文件名后缀（测试用于固定文件名）
     */
    internal fun writeExportText(
        dir: File,
        text: String,
        prepareDir: (File) -> Boolean = { it.exists() || it.mkdirs() },
        nameSuffix: String = SimpleDateFormat("yyyyMMdd-HHmmssSSS", Locale.US).format(Date()),
    ): File {
        if (!prepareDir(dir)) throw AudioEqIoException(AudioEqIoFailure.CreateDir)
        val now = System.currentTimeMillis()
        dir.listFiles()?.forEach { old ->
            if (old.isFile && now - old.lastModified() > EXPORT_TTL_MS) old.delete()
        }
        val fileName = "pjm-audio-eq-$nameSuffix.json"
        val target = File(dir, fileName)
        val temp = File(dir, fileName + ".tmp")
        try {
            temp.writeText(text, Charsets.UTF_8)
            if (!temp.renameTo(target)) {
                temp.delete()
                throw AudioEqIoException(AudioEqIoFailure.WriteFile)
            }
        } catch (e: AudioEqIoException) {
            throw e
        } catch (e: Exception) {
            temp.delete()
            throw AudioEqIoException(AudioEqIoFailure.WriteFile, e)
        }
        return target
    }

    private fun writeExportFileOnIo(
        context: Context,
        payload: AudioEqExport,
    ): File {
        val text =
            try {
                AudioEqExport.encode(payload)
            } catch (e: Exception) {
                throw AudioEqIoException(AudioEqIoFailure.Unknown(e.technicalDetail()), e)
            }
        return writeExportText(File(context.cacheDir, EXPORT_DIR), text)
    }

    private fun readTextOnIo(
        context: Context,
        uri: Uri,
    ): String {
        val resolver = context.contentResolver
        val declared =
            declaredBytes {
                resolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
            }
        if (exceedsLimit(declared)) throw AudioEqIoException(AudioEqIoFailure.TooLarge)
        val input =
            try {
                resolver.openInputStream(uri) ?: throw AudioEqIoException(AudioEqIoFailure.ReadFailed)
            } catch (e: AudioEqIoException) {
                throw e
            } catch (e: Exception) {
                throw AudioEqIoException(AudioEqIoFailure.ReadFailed, e)
            }
        return readBounded(input)
    }

    /** 技术细节：异常 message，缺失时退回类名（不引入任何内置中文文案）。 */
    private fun Throwable.technicalDetail(): String = message?.takeIf { it.isNotBlank() } ?: javaClass.simpleName
}
