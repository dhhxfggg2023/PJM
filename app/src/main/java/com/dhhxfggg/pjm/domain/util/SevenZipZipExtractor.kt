package com.dhhxfggg.pjm.domain.util

import android.content.Context
import com.dhhxfggg.pjm.R
import kotlinx.coroutines.ensureActive
import org.apache.commons.compress.archivers.zip.ZipFile
import java.io.InputStream
import java.nio.channels.FileChannel
import kotlin.coroutines.coroutineContext

/**
 * ZIP 解压通道（从 [SevenZipUtils] 拆出，负责明文 commons-compress 与加密 zip4j 两条路径）。
 *
 * - 明文：commons-compress `ZipFile`，文件名统一走 [ZipCharsetProbe]（EFS → CRC 0x7075 → UTF-8/GBK），
 *   每条目比对 CRC32；
 * - 加密：zip4j `ZipInputStream`（ZipCrypto / AES，自带解密与 CRC），文件名按中央目录槽位映射回 `ZipCharsetProbe` 还原结果，
 *   AES MAC 失败等流错误在「本次确实遇到加密条目」时统一归为 `EncryptedArchiveException` 触发换密码。
 */
internal object SevenZipZipExtractor {
    suspend fun extractZip(
        context: Context,
        channel: FileChannel,
        password: CharArray?,
        fileName: String,
        onStatus: (String) -> Unit,
        onProgress: (Long) -> Unit,
        onEntry: suspend (String, InputStream) -> Unit,
    ) {
        try {
            ZipFile.builder().setSeekableByteChannel(channel).setUseUnicodeExtraFields(false).get().use { zipFile ->
                val encrypted = ZipCharsetProbe.needsPassword(zipFile)
                precheckZip(context, zipFile, channel.size())
                if (encrypted) {
                    if (password == null) throw SevenZipUtils.EncryptedArchiveException(fileName)
                    extractZipWithPassword(context, channel, zipFile, password, fileName, onStatus, onProgress, onEntry)
                    return
                }
                readZipEntries(context, zipFile, onStatus, onProgress, onEntry)
            }
        } catch (e: SevenZipUtils.EncryptedArchiveException) {
            throw e
        } catch (e: Exception) {
            if (e is SevenZipUtils.InsufficientStorageException || e is kotlinx.coroutines.CancellationException) throw e
            if (SevenZipUtils.isPasswordError(e)) throw SevenZipUtils.EncryptedArchiveException(fileName)
            throw e
        }
    }

    suspend fun readZipEntries(
        context: Context,
        zipFile: ZipFile,
        onStatus: (String) -> Unit,
        onProgress: (Long) -> Unit,
        onEntry: suspend (String, InputStream) -> Unit,
    ) {
        val entries = zipFile.entries
        while (entries.hasMoreElements()) {
            coroutineContext.ensureActive()
            val entry = entries.nextElement()
            if (!entry.isDirectory) {
                val displayName = ZipCharsetProbe.displayName(entry)
                zipFile.getInputStream(entry).use { input ->
                    onStatus(context.getString(R.string.status_extracting, displayName))
                    val crc = java.util.zip.CRC32()
                    val verifying =
                        object : java.io.FilterInputStream(input) {
                            override fun read(): Int {
                                val b = super.read()
                                if (b >= 0) crc.update(b)
                                return b
                            }

                            override fun read(
                                b: ByteArray,
                                off: Int,
                                len: Int,
                            ): Int {
                                val n = super.read(b, off, len)
                                if (n > 0) crc.update(b, off, n)
                                return n
                            }
                        }
                    val nonClosing =
                        object : java.io.FilterInputStream(verifying) {
                            override fun close() {}
                        }
                    onEntry(displayName, SevenZipUtils.BatchProgressInputStream(nonClosing, onProgress))
                    val sink = ByteArray(DEFAULT_SINK_SIZE)
                    while (nonClosing.read(sink, 0, sink.size) != -1) { }
                    val expected = entry.crc
                    if (expected >= 0 && crc.value != expected) {
                        throw java.util.zip.ZipException(
                            "CRC 校验失败（数据已损坏）: $displayName 期望=${java.lang.Long.toHexString(expected)} 实际=${java.lang.Long.toHexString(crc.value)}",
                        )
                    }
                }
            }
        }
    }

    internal fun precheckZip(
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
        val required = ArchiveSpacePrecheck.requiredSpaceFor(declaredTotal, archiveSize)
        if (required == null) throw SevenZipUtils.InsufficientStorageException(context)
        CabinetManager.ensureDiskSpace(context, required)
    }

    private suspend fun extractZipWithPassword(
        context: Context,
        channel: FileChannel,
        centralZip: ZipFile,
        password: CharArray,
        fileName: String,
        onStatus: (String) -> Unit,
        onProgress: (Long) -> Unit,
        onEntry: suspend (String, InputStream) -> Unit,
    ) {
        data class CentralSlot(
            val localHeaderOffset: Long,
            val displayName: String,
            val encrypted: Boolean,
        )
        val slots = ArrayList<CentralSlot>()
        val centralEntries = centralZip.entries
        while (centralEntries.hasMoreElements()) {
            val e = centralEntries.nextElement()
            if (!e.isDirectory) {
                slots.add(CentralSlot(e.localHeaderOffset, ZipCharsetProbe.displayName(e), ZipCharsetProbe.hasEncryptionFlag(e)))
            }
        }
        // zip4j 的 ZipInputStream 按 local header 在文件中的物理顺序流式读取；
        // 若中央目录顺序与本地头顺序不同（某些打包工具重排目录），按 localHeaderOffset 升序一一对应才不会张冠李戴。
        val physicalSlots = ArrayDeque(slots.sortedBy { it.localHeaderOffset })
        val readChannel =
            java.nio.channels.Channels
                .newInputStream(channel)
        var sawEncryptedEntry = false
        try {
            channel.position(0L)
            net.lingala.zip4j.io.inputstream.ZipInputStream(readChannel, password).use { zip ->
                var header = zip.nextEntry
                while (header != null) {
                    coroutineContext.ensureActive()
                    if (!header.isDirectory) {
                        val slot = physicalSlots.removeFirstOrNull()
                        val displayName = slot?.displayName ?: header.fileName ?: "unk"
                        val encryptedEntry = slot?.encrypted ?: header.isEncrypted
                        if (encryptedEntry) sawEncryptedEntry = true
                        onStatus(context.getString(R.string.status_extracting, displayName))
                        val nonClosing =
                            object : java.io.FilterInputStream(zip) {
                                override fun close() {}
                            }
                        onEntry(displayName, SevenZipUtils.BatchProgressInputStream(nonClosing, onProgress))
                        val sink = ByteArray(DEFAULT_SINK_SIZE)
                        while (nonClosing.read(sink, 0, sink.size) != -1) { }
                    }
                    header = zip.nextEntry
                }
            }
        } catch (e: Exception) {
            if (e is SevenZipUtils.EncryptedArchiveException ||
                e is SevenZipUtils.InsufficientStorageException ||
                e is kotlinx.coroutines.CancellationException
            ) {
                throw e
            }
            if (isZip4jPasswordError(e) || (sawEncryptedEntry && isStreamDataError(e))) {
                throw SevenZipUtils.EncryptedArchiveException(fileName)
            }
            throw e
        }
    }

    private fun isStreamDataError(e: Throwable): Boolean {
        var cur: Throwable? = e
        var depth = 0
        while (cur != null && depth < 6) {
            if (cur is java.io.EOFException || cur is java.util.zip.DataFormatException) return true
            val m = cur.message.orEmpty()
            if (m.contains("crc verification failed", true) ||
                m.contains("aes verification failed", true) ||
                m.contains("Invalid AES Mac", true) ||
                m.contains("corrupt", true) ||
                m.contains("inflate", true) ||
                m.contains("unexpected end", true) ||
                m.contains("truncated", true)
            ) {
                return true
            }
            if (cur.cause === cur) break
            cur = cur.cause
            depth++
        }
        return false
    }

    private fun isZip4jPasswordError(e: Exception): Boolean {
        var cur: Throwable? = e
        var depth = 0
        while (cur != null && depth < 6) {
            if (cur is net.lingala.zip4j.exception.ZipException) {
                val t = cur.type
                if (t == net.lingala.zip4j.exception.ZipException.Type.WRONG_PASSWORD ||
                    t == net.lingala.zip4j.exception.ZipException.Type.UNSUPPORTED_ENCRYPTION
                ) {
                    return true
                }
                // ZipCrypto 密码恰好蒙混通过头部校验（约 1/256 概率）时，zip4j 抛 CHECKSUM_MISMATCH：
                // 对候选密码来说同样属于「这个密码不对」，不能当成普通解压失败终止后续候选。
                if (t == net.lingala.zip4j.exception.ZipException.Type.CHECKSUM_MISMATCH) return true
            }
            val msg = cur.message.orEmpty()
            if (msg.contains("password", true) ||
                msg.contains("decrypt", true) ||
                msg.contains("wrong password", true) ||
                msg.contains("incorrect header check", true) ||
                msg.contains("unknown compression method", true)
            ) {
                return true
            }
            if (cur.cause === cur) break
            cur = cur.cause
            depth++
        }
        return false
    }

    private const val DEFAULT_SINK_SIZE = 8192
}
