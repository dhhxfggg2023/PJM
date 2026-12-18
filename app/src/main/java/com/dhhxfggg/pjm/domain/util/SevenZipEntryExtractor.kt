package com.dhhxfggg.pjm.domain.util

import android.content.Context
import com.dhhxfggg.pjm.R
import kotlinx.coroutines.ensureActive
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.sevenz.SevenZMethod
import java.io.InputStream
import kotlin.coroutines.coroutineContext

/**
 * 7z 逐条目流式解压。
 *
 * 从 [SevenZipUtils] 拆出来：7z 的密码判定与条目读取是独立的一块，单独成文件后
 * [SevenZipUtils] 只保留分派与公共分类逻辑，不再继续膨胀。
 *
 * 调用方（[SevenZipUtils.dispatch]）已经打开了 [s7f] 并做完空间预检，这里直接复用同一个实例：
 * 不再重新打开一遍解析头部；本函数在 finally 里负责关闭它。
 */
internal object SevenZipEntryExtractor {
    private const val DEFAULT_SINK_SIZE = 8192

    suspend fun extract(
        context: Context,
        s7f: SevenZFile,
        password: CharArray?,
        fileName: String,
        onStatus: (String) -> Unit,
        onProgress: (Long) -> Unit,
        onEntry: suspend (String, InputStream) -> Unit,
    ) {
        // 是否遇到过加密条目。密码错误与「内容真损坏」在中下层抛的是同一族异常，
        // 只有加密包才可能由密码引起，靠这个标记把两者分开。
        var sawEncryptedEntry = false
        try {
            var entry = s7f.nextEntry
            while (entry != null) {
                coroutineContext.ensureActive()
                if (!entry.isDirectory) {
                    // 条目头里声明了 AES256SHA256 就是「有密码才解得开」，与是否已给密码无关。
                    // 7z 的加密只覆盖内容流、条目头照常可读，所以必须在这里主动拦下。
                    // 只在还没有密码时拦下：已给密码就继续读，密码对不对由下面的
                    // 内容损坏判据决定（否则正确密码也会被反复要求输入）。
                    if (isEntryEncrypted(entry)) {
                        sawEncryptedEntry = true
                        if (password == null) throw SevenZipUtils.EncryptedArchiveException(fileName)
                    }
                    onStatus(context.getString(R.string.status_extracting, entry.name))
                    val entryStream = s7f.getInputStream(entry)
                    val progressStream = SevenZipUtils.BatchProgressInputStream(entryStream, onProgress)
                    // 统计实际解出的字节数：7z 的 AES 解密不校验密码，密码错误时
                    // 会解出一段长度不符的乱码而不是报错。调用方读干后比对声明大小，
                    // 是唯一不依赖下游抛异常的判据。
                    val counter = ByteCounter(progressStream)
                    counter.use { onEntry(entry.name ?: "unk", it) }
                    // 调用方可能没读到 EOF（例如只取前若干字节），这里补齐并结算
                    val sink = ByteArray(DEFAULT_SINK_SIZE)
                    while (counter.read(sink, 0, sink.size) != -1) { }
                    // 声明了大小才比对：流式 7z 的 size 可能为 -1（未知）
                    if (password != null && sawEncryptedEntry && entry.size >= 0 && counter.count != entry.size) {
                        throw SevenZipUtils.EncryptedArchiveException(fileName)
                    }
                }
                entry = s7f.nextEntry
            }
        } catch (e: Exception) {
            if (e is SevenZipUtils.EncryptedArchiveException) throw e
            // 密码错误时 7z 不报「密码错」，而是把解密出的乱码喂给 LZMA2，
            // 抛出 org.tukaani.xz.CorruptedInputException("Compressed data is corrupt")。
            // 已提供密码却出现内容损坏，只能是密码不对：必须回到密码框重试，
            // 不能报「解压失败」把加密包按原文件入库。
            if (password != null && sawEncryptedEntry && isContentCorruption(e)) throw SevenZipUtils.EncryptedArchiveException(fileName)
            if (SevenZipUtils.isPasswordError(e)) throw SevenZipUtils.EncryptedArchiveException(fileName)
            throw e
        } finally {
            runCatching { s7f.close() }
        }
    }

    /** 条目是否被 7z 的 AES256SHA256 加密 */
    private fun isEntryEncrypted(entry: SevenZArchiveEntry): Boolean = entry.contentMethods?.any { it.method == SevenZMethod.AES256SHA256 } == true

    /** 7z 密码错误的内容损坏判定：解密出乱码后交给解压器会抛 org.tukaani.xz.* 或校验和失败 */
    fun isContentCorruption(e: Exception): Boolean {
        if (e.javaClass.name.startsWith("org.tukaani.xz.")) return true
        val msg = e.message.orEmpty()
        return msg.contains("Compressed data is corrupt", ignoreCase = true) ||
            msg.contains("Corrupted", ignoreCase = true) ||
            msg.contains("range coder", ignoreCase = true) ||
            msg.contains("RangeCoder", ignoreCase = true) ||
            msg.contains("Checksum verification failed", ignoreCase = true)
    }

    /** 统计已读字节数的包装流，用于校验 7z 加密条目是否被正确解开 */
    private class ByteCounter(
        input: InputStream,
    ) : java.io.FilterInputStream(input) {
        var count: Long = 0L
            private set

        override fun read(): Int {
            val b = super.read()
            if (b >= 0) count++
            return b
        }

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int {
            val n = super.read(b, off, len)
            if (n > 0) count += n
            return n
        }
    }
}
