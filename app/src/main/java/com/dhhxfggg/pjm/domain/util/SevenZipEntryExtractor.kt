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
    private const val TAG = "SevenZipEntryExtractor"
    private const val DEFAULT_SINK_SIZE = 8192

    /** 密码快速预检只读第一个条目的开头这么多字节：足以让错误密码在压缩流头/校验和处暴露 */
    private const val PASSWORD_PROBE_BYTES = 8 * 1024

    /**
     * 用候选密码快速判断 7z 密码是否正确，避免把整包解成乱码、写到盘上再回滚。
     *
     * 7z 的 AES 不校验密码：错误密码会一路解出乱码，只有解压器/校验和读到最后才发现，
     * 而记住的密码可能是好几个，逐个全量试代价极高。这里只打开（头部加密在打开时就要过
     * 条目表 CRC，错密码当场失败），再读第一个条目的前 8KB：
     * - 头部加密 / 压缩包损坏：打开或读取时抛异常 → 判定不对；
     * - 内容加密：只读开头有限字节，错密码多数在 LZMA2 头/校验和处暴露；极少数蒙混过关的
     *   由正式解压的 size 校验 + 回滚兜底，不再为每个候选完整解码整个首条目；
     * - 未加密（或没有 AES 条目）：返回 true，交给真正的解压去决定。
     *
     * 结论只是「值得继续试」而不是最终裁决：未压缩的 AES 包错误密码读开头不会报错，
     * 这种情况下仍由后续完整解压的损坏判定兜底。
     */
    fun passwordLikelyCorrect(
        context: Context,
        uri: android.net.Uri,
        password: CharArray,
    ): Boolean {
        // 只读探针，不能把真实 URI 流留给调用方：独立打开、独立关闭。
        return try {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                java.io.FileInputStream(pfd.fileDescriptor).use { fis ->
                    passwordLikelyCorrectWithChannel(fis.channel, password)
                }
            } ?: false
        } catch (e: Exception) {
            // 打开阶段失败（头部加密的错密码/损坏）或读取开头即损坏：这个候选不对
            PjmLogger.d(TAG, "候选密码探针未通过: ${e.javaClass.simpleName}")
            false
        }
    }

    private fun passwordLikelyCorrectWithChannel(
        channel: java.nio.channels.SeekableByteChannel,
        password: CharArray,
    ): Boolean {
        return try {
            val sevenZ = ArchiveSpacePrecheck.openSevenZ(channel, password)
            try {
                var entry = sevenZ.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory && entry.size > 0) {
                        if (!isEntryEncrypted(entry)) return true
                        val buffer = ByteArray(PASSWORD_PROBE_BYTES)
                        var remaining = PASSWORD_PROBE_BYTES
                        while (remaining > 0) {
                            val n = sevenZ.read(buffer, 0, remaining)
                            if (n < 0) break
                            remaining -= n
                        }
                        return true
                    }
                    entry = sevenZ.nextEntry
                }
                true
            } finally {
                runCatching { sevenZ.close() }
            }
        } catch (e: Exception) {
            PjmLogger.d(TAG, "候选密码探针未通过: ${e.javaClass.simpleName}")
            false
        }
    }

    /**
     * 多候选密码先用快速探针过滤（7z 才有必要）；全部被否掉时抛「需要密码」，
     * 与逐个全量试完的结果一致。非 7z 或只有一个候选时原样返回，调用方照常试。
     */
    fun prefilterCandidates(
        context: Context,
        uri: android.net.Uri,
        archiveName: String,
        candidates: List<String>,
        openChannel: () -> java.nio.channels.SeekableByteChannel,
    ): List<String> {
        val format = ArchiveFormatSniffer.resolve(context, uri, archiveName)
        return prefilterCandidatesByChannel(channelProvider = openChannel, archiveName = archiveName, format = format, candidates = candidates)
    }

    /** 基于已落盘 File 的 7z 快速探针：直接复用私有文件句柄，不再重读 URI */
    fun prefilterCandidatesForFile(
        file: java.io.File,
        archiveName: String,
        candidates: List<String>,
    ): List<String> {
        val format = ArchiveFormatSniffer.sniffOrNull(file) ?: SevenZipUtils.formatOf(archiveName)
        if (format != SevenZipUtils.ArchiveFormat.SEVEN_Z || candidates.size <= 1) return candidates
        return prefilterCandidatesByChannel(channelProvider = { java.io.FileInputStream(file).channel }, archiveName = archiveName, format = format, candidates = candidates)
    }

    private fun prefilterCandidatesByChannel(
        channelProvider: () -> java.nio.channels.SeekableByteChannel,
        archiveName: String,
        format: SevenZipUtils.ArchiveFormat,
        candidates: List<String>,
    ): List<String> {
        val filtered =
            if (format == SevenZipUtils.ArchiveFormat.SEVEN_Z && candidates.size > 1) {
                candidates.filter { candidate ->
                    val chars = candidate.toCharArray()
                    try {
                        channelProvider().use { ch -> passwordLikelyCorrectWithChannel(ch, chars) }
                    } finally {
                        java.util.Arrays.fill(chars, '0')
                    }
                }
            } else {
                candidates
            }
        if (filtered.isEmpty()) throw SevenZipUtils.EncryptedArchiveException(archiveName)
        return filtered
    }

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
                    // 必须直接读 s7f 本身（顺序流），不能在 nextEntry() 之后再调 getInputStream(entry)：
                    // 后者走随机访问分支，会重开整个固实块并从头解压跳过前面所有条目，
                    // 在固实压缩包上形成 O(N²) 重复解压（几百 MB 的包要跑几分钟都解不完前几个条目）。
                    // close() 置为空操作：调用方关闭包装流时不能关掉共享的 SevenZFile 流。
                    val currentEntryStream =
                        object : InputStream() {
                            override fun read(): Int = s7f.read()

                            override fun read(
                                b: ByteArray,
                                off: Int,
                                len: Int,
                            ): Int = s7f.read(b, off, len)

                            override fun close() {}
                        }
                    val progressStream = SevenZipUtils.BatchProgressInputStream(currentEntryStream, onProgress)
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
