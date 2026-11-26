package com.dhhxfggg.pjm.domain.util

import android.content.Context
import android.net.Uri
import com.dhhxfggg.pjm.R
import com.github.junrar.Archive
import com.github.junrar.rarfile.FileHeader
import kotlinx.coroutines.ensureActive
import org.apache.commons.compress.PasswordRequiredException
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.zip.ZipFile
import java.io.File
import java.io.InputStream
import java.nio.channels.FileChannel
import java.util.Arrays
import kotlin.coroutines.coroutineContext

/**
 * 压缩包解压：按扩展名分派到 7z、rar 与 zip 三条通道，统一输出条目流。
 *
 * 解压前校验剩余空间与膨胀比；条目内容由调用方回调接收，失败时不做任何静默降级。
 */
object SevenZipUtils {
    private const val TAG = "SevenZipUtils"

    /** 解压总体积相对压缩包体积的上限倍数，用于压缩炸弹防护 */
    private const val MAX_EXPANSION_RATIO = 50L

    class EncryptedArchiveException(
        val fileName: String,
    ) : Exception()

    class InsufficientStorageException(
        context: Context,
    ) : Exception(context.getString(R.string.error_insufficient_storage_extract))

    /**
     * 无法从 URI 打开输入流（provider 失效、权限撤销、文件已删除）。
     *
     * 必须在打开失败时抛出：静默跳过会让后续逻辑对着空临时文件解压，
     * 得到不可预期的解析异常，甚至被误报成「解压中失败」。
     * [isNotArchiveError] 会把它归类为 [ExtractOutcome.NOT_AN_ARCHIVE]，
     * 使调用方回退为按普通文件入库。
     */
    class NotAnArchiveException(
        message: String,
    ) : Exception(message)

    /**
     * 解压结果。
     *
     * 必须区分两种情况，用布尔返回值无法表达：
     * 1. 文件不是可解开的压缩包 —— 应回退为按普通文件入库
     * 2. 解压中途失败（损坏、空间不足）—— 必须报错，不得静默降级
     * 混为一谈会把失败当成功：部分条目已入库、原压缩包又存一份，失败计数不增加，
     * 界面显示全部成功。
     */
    enum class ExtractOutcome {
        /** 已按压缩包解出内容 */
        EXTRACTED,

        /** 不是本工具支持的压缩包或根本打不开；调用方应按普通文件入库 */
        NOT_AN_ARCHIVE,

        /** 解压过程中失败；调用方必须回滚已解出的条目并向用户报错 */
        FAILED,
    }

    suspend fun extractArchive(
        context: Context,
        uri: Uri,
        password: CharArray? = null,
        onStatus: (String) -> Unit = {},
        onProgress: (Long) -> Unit = {},
        onEntry: suspend (String, InputStream) -> Unit,
    ): ExtractOutcome {
        val appContext = context.applicationContext
        val fileName = FileUtils.getFileName(appContext, uri)
        // password 是调用方在多个并发任务间共享的数组，各任务必须只操作自己的副本：
        // 否则先结束的任务在 finally 里清零，会把其余任务正在读的密码抹成 '0'，
        // 表现为密码正确却报需要密码
        val localPassword = password?.copyOf()

        return try {
            appContext.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                // 必须显式关闭这个 FileInputStream：外层 pfd.use 关闭的是同一个 fd，
                // 流本身不关会持有已失效的 fd 号，GC 终结时可能关掉被复用的其它 fd。
                // 关闭顺序固定：ZipFile 或 SevenZFile 先关 channel，再由 fis 自己关（幂等），最后 pfd 关 fd。
                java.io.FileInputStream(pfd.fileDescriptor).use { fis ->
                    val channel = fis.channel
                    val lowerName = fileName.lowercase()
                    when {
                        lowerName.endsWith(".7z") ->
                            extract7z(appContext, channel, localPassword, fileName, onStatus, onProgress, onEntry)
                        lowerName.endsWith(".rar") -> {
                            processWithTempFile(appContext, uri, fileName) { tempFile ->
                                extractRar(tempFile, localPassword, fileName, onStatus, onEntry)
                            }
                        }
                        else -> extractZip(appContext, channel, localPassword, fileName, onStatus, onProgress, onEntry)
                    }
                    ExtractOutcome.EXTRACTED
                }
            } ?: ExtractOutcome.NOT_AN_ARCHIVE
        } catch (e: EncryptedArchiveException) {
            throw e
        } catch (e: Exception) {
            coroutineContext.ensureActive()
            PjmLogger.e(TAG, "解压失败: $fileName", e)
            // 区分「根本不是压缩包」与「解压中失败」：
            // ZipException、EOF 等说明文件本身无效，回退普通入库；
            // IO 错误、空间不足、压缩炸弹属于真失败，必须上报
            if (isNotArchiveError(e)) ExtractOutcome.NOT_AN_ARCHIVE else ExtractOutcome.FAILED
        } finally {
            localPassword?.let { Arrays.fill(it, '0') }
        }
    }

    /** 判断异常是否表示「该文件根本不是有效压缩包」 */
    internal fun isNotArchiveError(e: Exception): Boolean =
        e is NotAnArchiveException ||
            e is java.util.zip.ZipException ||
            e is java.io.EOFException ||
            e is IllegalArgumentException ||
            e.message?.contains("not a valid", ignoreCase = true) == true ||
            e.message?.contains("Bad signature", ignoreCase = true) == true

    /**
     * zip 解压前校验剩余空间与膨胀比。
     *
     * 缺少预检时，写满 filesDir 会退化成「部分解压成功」的静默假成功。
     */
    private fun precheckZip(
        context: Context,
        zipFile: ZipFile,
        archiveSize: Long,
    ) {
        var declaredTotal = 0L
        val entries = zipFile.entries
        while (entries.hasMoreElements()) {
            val entry = entries.nextElement()
            if (!entry.isDirectory && entry.size > 0) declaredTotal += entry.size
        }
        if (archiveSize > 0 && declaredTotal > archiveSize * MAX_EXPANSION_RATIO) {
            throw InsufficientStorageException(context)
        }
        VaultManager.ensureDiskSpace(context, declaredTotal)
    }

    private suspend fun processWithTempFile(
        context: Context,
        uri: Uri,
        fileName: String,
        block: suspend (File) -> Unit,
    ) {
        val fileSize = FileUtils.getFileSize(context, uri)
        VaultManager.ensureDiskSpace(context, fileSize)

        val tempFile = File(context.cacheDir, "ext_idx_${System.nanoTime()}")
        try {
            // 拿不到输入流时不能继续对空临时文件解压：
            // 抛 NotAnArchiveException 会被归为 NOT_AN_ARCHIVE，调用方改为按普通文件入库
            val input =
                context.contentResolver.openInputStream(uri)
                    ?: throw NotAnArchiveException("Cannot open input stream for $fileName")
            input.use { src ->
                tempFile.outputStream().use { output -> src.copyTo(output, VaultManager.ADAPTIVE_BUFFER_SIZE) }
            }
            block(tempFile)
        } finally {
            VaultManager.shredFile(tempFile)
        }
    }

    private suspend fun extract7z(
        context: Context,
        channel: FileChannel,
        password: CharArray?,
        fileName: String,
        onStatus: (String) -> Unit,
        onProgress: (Long) -> Unit,
        onEntry: suspend (String, InputStream) -> Unit,
    ) {
        try {
            val builder = SevenZFile.builder().setSeekableByteChannel(channel)
            password?.let { builder.setPassword(it) }
            builder.get().use { s7f ->
                var entry = s7f.nextEntry
                while (entry != null) {
                    coroutineContext.ensureActive()
                    if (!entry.isDirectory) {
                        onStatus(context.getString(R.string.status_extracting, entry.name))
                        val entryStream = s7f.getInputStream(entry)
                        val progressStream = BatchProgressInputStream(entryStream, onProgress)
                        progressStream.use { onEntry(entry.name ?: "unk", it) }
                    }
                    entry = s7f.nextEntry
                }
            }
        } catch (e: Exception) {
            if (isPasswordError(e)) throw EncryptedArchiveException(fileName)
            throw e
        }
    }

    private suspend fun extractZip(
        context: Context,
        channel: FileChannel,
        password: CharArray?,
        fileName: String,
        onStatus: (String) -> Unit,
        onProgress: (Long) -> Unit,
        onEntry: suspend (String, InputStream) -> Unit,
    ) {
        try {
            // commons-compress 的 ZipFile.Builder 没有 setPassword；支持密码的是构造器
            // ZipFile(channel, charset, password, useUnicodeExtraFields)。
            // 之前形参改名成 _password 后从不使用，加密 ZIP 永远解不开、只报「需要密码」。
            val passwordString = password?.let { String(it) }
            ZipFile(channel, null, passwordString, true).use { zipFile ->
                precheckZip(context, zipFile, channel.size())
                val entries = zipFile.entries
                while (entries.hasMoreElements()) {
                    coroutineContext.ensureActive()
                    val entry = entries.nextElement()
                    if (!entry.isDirectory) {
                        zipFile.getInputStream(entry).use { input ->
                            onStatus(context.getString(R.string.status_extracting, entry.name))
                            onEntry(entry.name, BatchProgressInputStream(input, onProgress))
                        }
                    }
                }
            }
        } catch (e: Exception) {
            if (isPasswordError(e)) throw EncryptedArchiveException(fileName)
            throw e
        }
    }

    private suspend fun extractRar(
        file: File,
        password: CharArray?,
        fileName: String,
        _onStatus: (String) -> Unit,
        onEntry: suspend (String, InputStream) -> Unit,
    ) {
        try {
            Archive(file, password?.let { String(it) }).use { archive ->
                if (archive.isEncrypted) throw EncryptedArchiveException(fileName)
                var header: FileHeader? = archive.nextFileHeader()
                while (header != null) {
                    coroutineContext.ensureActive()
                    if (!header.isDirectory) {
                        val name = header.fileName ?: "unk"
                        archive.getInputStream(header).use { onEntry(name, it) }
                    }
                    header = archive.nextFileHeader()
                }
            }
        } catch (e: Exception) {
            if (e.message?.contains("password", true) == true) throw EncryptedArchiveException(fileName)
            throw e
        }
    }

    private fun isPasswordError(e: Exception): Boolean =
        (e is PasswordRequiredException) ||
            (
                e.message?.contains(
                    "password",
                    ignoreCase = true,
                ) == true
            ) ||
            (e.message?.contains("decrypt", ignoreCase = true) == true)

    /**
     * 每 64KB 汇报一次进度，降低回调开销
     */
    private class BatchProgressInputStream(
        val input: InputStream,
        val onProgress: (Long) -> Unit,
    ) : InputStream() {
        private var bytesReadSinceLastReport = 0L

        override fun read(): Int = input.read().also { if (it != -1) report(1) }

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int = input.read(b, off, len).also { if (it > 0) report(it.toLong()) }

        private fun report(n: Long) {
            bytesReadSinceLastReport += n
            if (bytesReadSinceLastReport >= 65536) {
                onProgress(bytesReadSinceLastReport)
                bytesReadSinceLastReport = 0
            }
        }

        override fun close() {
            if (bytesReadSinceLastReport > 0) onProgress(bytesReadSinceLastReport)
            input.close()
        }
    }
}
