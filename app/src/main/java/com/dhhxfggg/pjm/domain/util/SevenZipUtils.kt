package com.dhhxfggg.pjm.domain.util

import android.content.Context
import android.net.Uri
import com.dhhxfggg.pjm.R
import com.github.junrar.Archive
import com.github.junrar.rarfile.FileHeader
import kotlinx.coroutines.ensureActive
import org.apache.commons.compress.PasswordRequiredException
import org.apache.commons.compress.archivers.zip.UnsupportedZipFeatureException
import org.apache.commons.compress.archivers.zip.ZipFile
import org.apache.commons.compress.archivers.zip.ZipSplitReadOnlySeekableByteChannel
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

    /** CRC 校验前把流读干用的缓冲区大小；内容已被调用方处理，这里只求读得快 */
    private const val DEFAULT_SINK_SIZE = 8192

    class EncryptedArchiveException(
        val fileName: String,
    ) : Exception()

    /**
     * 解压通道。
     *
     * 单独列出来是因为**分卷**要按格式决定怎么拼：
     * zip / 7z 的分卷是「字节连起来就是原文件」，rar 的分卷每卷带独立卷头，
     * 只能交给 junrar 按卷名一巻一巻读。把格式当成显式参数，
     * 就不会出现「分卷拼接方式」和「扩展名猜测」两处各判一次的情况。
     */
    enum class ArchiveFormat {
        ZIP,
        SEVEN_Z,
        RAR,
        TAR,
        TAR_GZ,
        TAR_BZ2,
        TAR_XZ,
    }

    /**
     * 按扩展名选通道。
     *
     * tar / gz / bz2 / xz 归 tar 家族通道，7z/rar 各归其位，其余默认 zip。
     */
    internal fun formatOf(fileName: String): ArchiveFormat {
        val lower = fileName.lowercase()
        return when {
            lower.endsWith(".tar.gz") || lower.endsWith(".tgz") -> ArchiveFormat.TAR_GZ
            lower.endsWith(".tar.bz2") || lower.endsWith(".tbz2") || lower.endsWith(".tbz") -> ArchiveFormat.TAR_BZ2
            lower.endsWith(".tar.xz") || lower.endsWith(".txz") -> ArchiveFormat.TAR_XZ
            lower.endsWith(".gz") -> ArchiveFormat.TAR_GZ
            lower.endsWith(".bz2") -> ArchiveFormat.TAR_BZ2
            lower.endsWith(".xz") -> ArchiveFormat.TAR_XZ
            TarLikeArchiveExtractor.isTarLikeName(lower) -> ArchiveFormat.TAR
            else ->
                when (FileUtils.getFileExtension(fileName)) {
                    "7z" -> ArchiveFormat.SEVEN_Z
                    "rar" -> ArchiveFormat.RAR
                    else -> ArchiveFormat.ZIP
                }
        }
    }

    class InsufficientStorageException(
        context: Context,
    ) : Exception(context.getString(R.string.error_insufficient_storage_extract))

    /**
     * 无法从 URI 打开输入流（provider 失效、权限撤销、文件已删除）。
     *
     * 必须在打开失败时抛出：静默跳过会让后续逻辑对着空临时文件解压，
     * 得到不可预期的解析异常，甚至被误报成「解压中失败」。
     * 解压通道将其归为「不是压缩包」时（魔数未命中且未解出条目），
     * 调用方回退为按普通文件入库。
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
        // 只有第三方 content URI 才物化；file:// 直接走原路径，避免递归。
        if (uri.scheme == "content") {
            // 若调用方已传入格式为 tar 家族（或文件头魔数），仍由 materializeAndExtract 走 filesDir 物化
            return ArchiveUriMaterializer.materializeAndExtract(appContext, uri, fileName, password, onStatus, onProgress, onEntry)
        }
        val localPassword = password?.copyOf()

        // 截断的 zip、CRC 错、不支持的压缩方法都会在中途抛 ZipException/EOFException/
        // IllegalArgumentException，把这些异常一律归类为 NOT_AN_ARCHIVE 是不行的：
        // 只有一个条目都没解出来过才可判「不是压缩包」；截断/坏 CRC 都算解压失败。
        var extractedEntries = 0
        val countingEntry: suspend (String, InputStream) -> Unit = { name, stream ->
            onEntry(name, stream)
            extractedEntries++
        }

        return try {
            appContext.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                // 必须显式关闭这个 FileInputStream：外层 pfd.use 关闭的是同一个 fd，
                // 流本身不关会持有已失效的 fd 号，GC 终结时可能关掉被复用的其它 fd。
                // 关闭顺序固定：ZipFile 或 SevenZFile 先关 channel，再由 fis 自己关（幂等），最后 pfd 关 fd。
                java.io.FileInputStream(pfd.fileDescriptor).use { fis ->
                    val channel = fis.channel
                    val format = ArchiveFormatSniffer.resolve(appContext, uri, fileName)
                    if (format == ArchiveFormat.RAR || format in TAR_FAMILY) {
                        // RAR 必须整包落临时文件（junrar 只接受 File），
                        // 但**临时文件要放在 filesDir 而不是 cacheDir**（#50）：
                        // cacheDir 与 filesDir 在同一卷上，2GB 的包等于双倍磁盘占用，
                        // 而 filesDir 是资源柜所在目录、必然有足够空间装下这个包。
                        materializeToTempFile(appContext, uri, fileName, inCabinetDir = true) { tempFile ->
                            dispatch(
                                appContext,
                                channel,
                                tempFile.length(),
                                tempFile,
                                format,
                                localPassword,
                                fileName,
                                null,
                                onStatus,
                                onProgress,
                                countingEntry,
                            )
                        }
                    } else {
                        dispatch(
                            appContext,
                            channel,
                            channel.size(),
                            null,
                            format,
                            localPassword,
                            fileName,
                            uri,
                            onStatus,
                            onProgress,
                            countingEntry,
                        )
                    }
                    ExtractOutcome.EXTRACTED
                }
            } ?: run {
                // 拿不到 ParcelFileDescriptor（部分云盘/特殊 provider 只给输入流）时，
                // 不能无条件判「不是压缩包」：魔数命中说明它确实是压缩包，
                // 打不开属于失败。判据必须与 catch 分支同源，只有一处。
                classifyFailure(0, looksLikeArchive(appContext, uri))
            }
        } catch (e: EncryptedArchiveException) {
            throw e
        } catch (e: Exception) {
            coroutineContext.ensureActive()
            PjmLogger.e(TAG, "解压失败: $fileName", e)
            // 区分「根本不是压缩包」与「解压中失败」。
            // 判据有两条，缺一不可：
            //  1) 异常类型本身像是「格式不对」；
            //  2) 一个条目都没解出来过 —— 已经解出过内容说明它确实是能打开的压缩包，
            //     此后的失败（截断、CRC、不支持的压缩方法）都属于「解压中途失败」，必须上报。
            // 只看第 1 条的话，截断的 zip 会被降级成「按普通文件入库」且不计失败，
            // 用户看到的是成功，库里的坏包却永远打不开。
            // 补充判据是「文件头魔数」：
            //   - 魔数命中 = 它确实是压缩包，坏的也该报失败，不能悄悄按普通文件入库；
            //   - 魔数不命中且一个条目都没解出来 = 名字像压缩包、内容是别的东西，回退普通入库。
            // 也不能只看异常类型：commons-compress 把「EOCD 损坏」和「压根不是 zip」
            // 包成同一条 IOException，截断包会被误判成「不是压缩包」。
            classifyFailure(extractedEntries, ArchiveFormatSniffer.looksLikeArchive(appContext, uri))
        } finally {
            localPassword?.let { Arrays.fill(it, '0') }
        }
    }

    /**
     * 按格式分派到具体通道。
     *
     * @param archiveSize 压缩包总体积（rar 传临时文件长度），用于空间/膨胀比预检
     * @param rarFile rar 通道必须拿得到落盘的整包；其它格式传 null
     * @param probeUri 供预检单独打开一个流读取条目表；为 null 表示没有独立来源
     */
    private suspend fun dispatch(
        context: Context,
        channel: FileChannel,
        archiveSize: Long,
        rarFile: File?,
        format: ArchiveFormat,
        password: CharArray?,
        fileName: String,
        probeUri: Uri?,
        onStatus: (String) -> Unit,
        onProgress: (Long) -> Unit,
        onEntry: suspend (String, InputStream) -> Unit,
    ) {
        when (format) {
            ArchiveFormat.SEVEN_Z -> {
                // 7z 也要做空间预检（#47）：
                // 只有 zip 有 precheckZip（膨胀比 + 空间），
                // 一个高压缩比的 7z 可以把 filesDir 写满。
                // 预检必须带上密码：头部加密的 7z 没有密码读不到条目表，
                // 而读不到条目表时预检会报「需要密码」（而不是空间不足）。
                try {
                    // 与真正的解压共用同一个 SevenZFile 实例做预检，避免头部加密/超大条目表的 7z
                    // 被完整打开并解析两遍（预检一遍、解压又一遍）。
                    val s7f = ArchiveSpacePrecheck.openSevenZ(channel, password)
                    var handedOff = false
                    try {
                        ArchiveSpacePrecheck.precheckSevenZFile(context, s7f, archiveSize)
                        handedOff = true
                        SevenZipEntryExtractor.extract(context, s7f, password, fileName, onStatus, onProgress, onEntry)
                    } finally {
                        if (!handedOff) s7f.close()
                    }
                } catch (e: SevenZipUtils.EncryptedArchiveException) {
                    // 预检只知道「这个包需要密码」，不知道它叫什么；
                    // 补上真实文件名再抛，界面弹的密码框才是这个包的名字。
                    throw EncryptedArchiveException(fileName)
                }
            }
            ArchiveFormat.RAR -> {
                val file = rarFile ?: throw NotAnArchiveException("RAR 需要先落临时文件: $fileName")
                // RAR 的展开体积由文件头声明，直接读；读不到就跳过预检（真正写盘时还有一道）。
                ArchiveSpacePrecheck.precheckDeclared(context, ArchiveSpacePrecheck.declaredRarSize(file))
                extractRar(context, file, password, fileName, onStatus, onEntry)
            }
            ArchiveFormat.ZIP -> SevenZipZipExtractor.extractZip(context, channel, password, fileName, onStatus, onProgress, onEntry)
            ArchiveFormat.TAR, ArchiveFormat.TAR_GZ, ArchiveFormat.TAR_BZ2, ArchiveFormat.TAR_XZ -> {
                val local = rarFile ?: throw NotAnArchiveException("tar 家族需要先落临时文件: $fileName")
                // 体积膨胀防护：按「累计解压字节数」限制不超过 MAX_DECLARED_BYTES 与合理膨胀比
                var written = 0L
                val guarded = java.io.PushbackInputStream(local.inputStream().buffered(), 600)
                guarded.use { buffered ->
                    // 读 512 字节头部检查 ustar；tar 魔数在偏移 257，若是未压缩 tar 可前看
                    val head = ByteArray(600)
                    val n = readUpTo(buffered, head)
                    if (n > 0) buffered.unread(head, 0, n)
                    val resolvedFormat =
                        if (format == ArchiveFormat.TAR && !TarLikeArchiveExtractor.looksLikeTarMagic(head, n)) {
                            // 裸 .tar 名字但头不是 ustar：看是否其实是 gzip/bzip2/xz 流
                            TarLikeArchiveExtractor.sniffFormat(head, n) ?: format
                        } else {
                            format
                        }
                    TarLikeArchiveExtractor.extract(
                        context = context,
                        format = resolvedFormat,
                        fileName = fileName,
                        input = buffered,
                        onStatus = onStatus,
                    ) { entryName, stream ->
                        val counting =
                            object : java.io.FilterInputStream(stream) {
                                override fun read(): Int = super.read().also { if (it >= 0) countByte(context, ++written) }

                                override fun read(
                                    b: ByteArray,
                                    off: Int,
                                    len: Int,
                                ): Int =
                                    super.read(b, off, len).also { nRead ->
                                        if (nRead > 0) {
                                            written += nRead
                                            countByte(context, written)
                                        }
                                    }
                            }
                        onEntry(entryName, counting)
                    }
                }
            }
        }
    }

    private val TAR_FAMILY = setOf(ArchiveFormat.TAR, ArchiveFormat.TAR_GZ, ArchiveFormat.TAR_BZ2, ArchiveFormat.TAR_XZ)

    private fun readUpTo(
        input: java.io.InputStream,
        out: ByteArray,
    ): Int {
        var total = 0
        while (total < out.size) {
            val n = input.read(out, total, out.size - total)
            if (n <= 0) break
            total += n
        }
        return total
    }

    private fun countByte(
        context: Context,
        written: Long,
    ) {
        if (written > ArchiveSpacePrecheck.MAX_DECLARED_BYTES) {
            throw InsufficientStorageException(context)
        }
    }

    /**
     * 解压一个**已经在磁盘上**的压缩包文件。
     *
     * 与 [extractArchive] 的区别只有「字节从哪来」：分卷拼接出来的临时文件没有可用的
     * content URI（它由本应用自己造，不需要也不该经过 provider），所以单开这一条入口。
     * 分类规则（[classifyFailure] / 加密包识别）与 URI 路径完全共用。
     */
    suspend fun extractArchiveFile(
        context: Context,
        file: File,
        displayName: String,
        format: ArchiveFormat,
        password: CharArray? = null,
        onStatus: (String) -> Unit = {},
        onProgress: (Long) -> Unit = {},
        onEntry: suspend (String, InputStream) -> Unit,
    ): ExtractOutcome {
        val appContext = context.applicationContext
        val localPassword = password?.copyOf()
        var extractedEntries = 0
        val countingEntry: suspend (String, InputStream) -> Unit = { name, stream ->
            onEntry(name, stream)
            extractedEntries++
        }
        return try {
            java.io.FileInputStream(file).use { fis ->
                dispatch(appContext, fis.channel, file.length(), file, format, localPassword, displayName, Uri.fromFile(file), onStatus, onProgress, countingEntry)
            }
            ExtractOutcome.EXTRACTED
        } catch (e: EncryptedArchiveException) {
            throw e
        } catch (e: Exception) {
            coroutineContext.ensureActive()
            PjmLogger.e(TAG, "解压失败（本地文件）: $displayName", e)
            classifyFailure(extractedEntries, looksLikeArchiveFile(file))
        } finally {
            localPassword?.let { Arrays.fill(it, '0') }
        }
    }

    /**
     * 解压 PKZIP 分卷（`X.z01` + `X.z02` + … + `X.zip`）。
     *
     * ### 为什么不能像 `.zip.001` 那样直接拼接
     * PKZIP 分卷每卷首部带「分卷签名」，中央目录里的偏移量是**相对本卷**的。
     * 把字节首尾相接会让后续卷里每个条目的偏移都错位 —— 目录能读、内容全错。
     * 所以只能交给 commons-compress 的 `ZipSplitReadOnlySeekableByteChannel`，
     * 它按卷号分别定位，`ZipFile` 见到这个通道类型才会按分卷口径解析偏移。
     *
     * ### 为什么整段包在 `catch (Throwable)`
     * 这个类（连同它的父类）声明了 `java.nio.file.Path` 类型的静态字段，
     * 而 `java.nio.file` 在 API 24/25 上不存在：类一加载就抛 `NoClassDefFoundError`。
     * 那是 `Error` 而不是 `Exception`，只 catch Exception 会让应用直接崩。
     * 分卷是低频输入，这里宁可退化成「按普通文件入库」也不能闪退。
     *
     * @param segments 按卷序排列的各卷（末卷为 `.zip`）
     */
    suspend fun extractZipSegments(
        context: Context,
        segments: List<File>,
        displayName: String,
        onStatus: (String) -> Unit = {},
        onProgress: (Long) -> Unit = {},
        onEntry: suspend (String, InputStream) -> Unit,
    ): ExtractOutcome {
        require(segments.isNotEmpty()) { "分卷至少一卷" }
        val appContext = context.applicationContext
        var extractedEntries = 0
        val countingEntry: suspend (String, InputStream) -> Unit = { name, stream ->
            onEntry(name, stream)
            extractedEntries++
        }
        val opened = mutableListOf<java.io.FileInputStream>()
        return try {
            val channels =
                segments.map { seg ->
                    val stream = java.io.FileInputStream(seg)
                    opened.add(stream)
                    stream.channel
                }
            val channel = ZipSplitReadOnlySeekableByteChannel(channels)
            ZipFile.builder().setSeekableByteChannel(channel).setUseUnicodeExtraFields(true).get().use { zipFile ->
                // 分卷 zip 与普通 zip 用同一套预检口径：按条目表声明的真实展开体积。
                SevenZipZipExtractor.precheckZip(appContext, zipFile, channel.size())
                SevenZipZipExtractor.readZipEntries(appContext, zipFile, onStatus, onProgress, countingEntry)
            }
            ExtractOutcome.EXTRACTED
        } catch (e: EncryptedArchiveException) {
            throw e
        } catch (e: Throwable) {
            coroutineContext.ensureActive()
            PjmLogger.e(TAG, "分卷 zip 解压失败: $displayName", e as? Exception)
            // 分卷本身标明了是 zip：解不开属于失败，不能悄悄当作「不是压缩包」——
            // 那会让调用方把用户选中的几卷当成普通文件收进库里，而用户以为解压过了。
            classifyFailure(extractedEntries, true)
        } finally {
            opened.forEach { runCatching { it.close() } }
        }
    }

    /**
     * 这些魔数说明「它确实是压缩包」—— 只是可能已经损坏/截断。
     *
     * 为什么要看魔数而不是看异常措辞：commons-compress 1.27 的 ZipFile 在构造阶段就把
     * 「尾部 EOCD 损坏」和「压根不是 zip」统一包成同一条
     * `IOException("Error reading Zip content from ...")`，两者无法从异常区分。
     * 只按措辞判定时，截断的 zip（下载不完整、传输中断 —— 最常见的损坏形态）会被
     * 归成 NOT_AN_ARCHIVE，调用方回滚半成品、按普通文件入库、失败数不增加，
     * 用户看到「全部成功」，库里躺着一个永远打不开的包。
     *
     * 判据简单且不可伪造：文件头命中这些签名 = 是压缩包格式，损坏就该报失败；
     * 不命中 = 名字像压缩包但内容是别的东西，允许回退成普通文件入库。
     */
    private val ARCHIVE_MAGIC: Map<ArchiveFormat, List<ByteArray>> =
        linkedMapOf(
            // ZIP：本地文件头、空归档、跨磁盘片段
            ArchiveFormat.ZIP to
                listOf(
                    byteArrayOf(0x50, 0x4B, 0x03, 0x04),
                    byteArrayOf(0x50, 0x4B, 0x05, 0x06),
                    byteArrayOf(0x50, 0x4B, 0x07, 0x08),
                ),
            // 7z：'7z' + 0xBC 0xAF 0x27 0x1C
            ArchiveFormat.SEVEN_Z to listOf(byteArrayOf(0x37, 0x7A, 0xBC.toByte(), 0xAF.toByte(), 0x27, 0x1C)),
            // RAR4 / RAR5
            ArchiveFormat.RAR to
                listOf(
                    byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07),
                    byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00),
                ),
            // gzip / bzip2 / xz（.tar.gz / .tgz / .gz 等）
            ArchiveFormat.TAR_GZ to listOf(byteArrayOf(0x1F, 0x8B.toByte())),
            ArchiveFormat.TAR_BZ2 to listOf(byteArrayOf('B'.code.toByte(), 'Z'.code.toByte(), 'h'.code.toByte())),
            ArchiveFormat.TAR_XZ to
                listOf(
                    byteArrayOf(
                        0xFD.toByte(),
                        '7'.code.toByte(),
                        'z'.code.toByte(),
                        'X'.code.toByte(),
                        'Z'.code.toByte(),
                        0,
                    ),
                ),
        )

    private val ARCHIVE_MAGIC_SIGNATURES: List<ByteArray> = ARCHIVE_MAGIC.values.flatten()

    /** 头部字节是否命中某个签名 */
    private fun matchesSignature(
        head: ByteArray,
        read: Int,
        sig: ByteArray,
    ): Boolean = read >= sig.size && sig.indices.all { head[it] == sig[it] }

    /**
     * 按文件头魔数判断格式。
     *
     * 分卷压缩包的内层扩展名可能根本不存在（`电影.001`），
     * 也可能与内容不符（有人把 7z 改名成 `.zip.001`）。魔数是唯一可信的判据。
     *
     * @param head 已读到的头部字节
     * @param read 实际读到的字节数（管道流常见短读）
     */
    internal fun sniffFormat(
        head: ByteArray,
        read: Int = head.size,
    ): ArchiveFormat? =
        ARCHIVE_MAGIC.entries
            .firstOrNull { (_, sigs) -> sigs.any { matchesSignature(head, read, it) } }
            ?.key

    /** 读文件头若干字节；读不到时返回 0 */
    private fun readHead(open: () -> InputStream?): Pair<ByteArray, Int> {
        val head = ByteArray(600)
        val read =
            try {
                open()?.use { stream ->
                    var total = 0
                    while (total < head.size) {
                        val n = stream.read(head, total, head.size - total)
                        if (n <= 0) break
                        total += n
                    }
                    total
                } ?: 0
            } catch (_: Exception) {
                0
            }
        return head to read
    }

    /** 读 URI 头部若干字节，判断它是否具有某种压缩包格式的魔数 */
    internal fun looksLikeArchive(
        context: Context,
        uri: Uri,
    ): Boolean {
        // 必须循环读到 8 字节或 EOF：ContentProvider / 管道流常见短读，
        // 只 read 一次时首读可能只有 4 字节，7z（6 字节）和 RAR5（8 字节）会被漏判，
        // 于是「截断的 7z」又回到「不是压缩包」的静默降级路径。
        val (head, read) = readHead { context.contentResolver.openInputStream(uri) }
        if (read <= 0) return false
        return ARCHIVE_MAGIC_SIGNATURES.any { matchesSignature(head, read, it) }
    }

    /** 同上，用于已经落盘的压缩包 */
    internal fun looksLikeArchiveFile(file: File): Boolean {
        val (head, read) = readHead { java.io.FileInputStream(file) }
        if (read <= 0) return false
        return ARCHIVE_MAGIC_SIGNATURES.any { matchesSignature(head, read, it) }
    }

    /**
     * 读一个已落盘文件的头部判断格式。
     *
     * 给分卷拼接用：`电影.001` 这种没有内层扩展名的分卷，拼出来的文件该按哪种格式解，
     * 只能由首卷魔数决定。
     *
     * @return null 表示头部不是任何已知压缩包格式
     */
    internal fun sniffFormatOfFile(file: File): ArchiveFormat? {
        val (head, read) = readHead { java.io.FileInputStream(file) }
        if (read <= 0) return null
        return sniffFormat(head, read)
            ?: if (TarLikeArchiveExtractor.looksLikeTarMagic(head, read)) ArchiveFormat.TAR else null
    }

    /** 异常归类：魔数命中或已解出过条目 = FAILED，否则 NOT_AN_ARCHIVE */
    internal fun classifyFailure(
        extractedEntries: Int,
        looksLikeArchive: Boolean,
    ): ExtractOutcome =
        if (extractedEntries == 0 && !looksLikeArchive) {
            ExtractOutcome.NOT_AN_ARCHIVE
        } else {
            ExtractOutcome.FAILED
        }

    /**
     * zip 解压前校验剩余空间与膨胀比。
     *
     * 缺少预检时，写满 filesDir 会退化成「部分解压成功」的静默假成功。
     */
    internal suspend fun materializeToTempFile(
        context: Context,
        uri: Uri,
        fileName: String,
        inCabinetDir: Boolean = false,
        block: suspend (File) -> Unit,
    ) {
        val fileSize = FileUtils.getFileSize(context, uri)
        CabinetManager.ensureDiskSpace(context, fileSize)

        val tempDir = if (inCabinetDir) context.filesDir else context.cacheDir
        // 名字里带上「临时文件」标记：万一某个扫描路径把它当成库内文件，
        // isTransientFile 也会把它排除掉，不会被写进索引。
        val tempFile = File(tempDir, "ext_idx_${System.nanoTime()}${CryptoUtils.TEMP_FILE_MARKER}")
        try {
            // 拿不到输入流时不能继续对空临时文件解压：
            // 抛 NotAnArchiveException 会被归为 NOT_AN_ARCHIVE，调用方改为按普通文件入库
            val input =
                context.contentResolver.openInputStream(uri)
                    ?: throw NotAnArchiveException("Cannot open input stream for $fileName")
            input.use { src ->
                tempFile.outputStream().use { output -> src.copyTo(output, CabinetManager.ADAPTIVE_BUFFER_SIZE) }
            }
            block(tempFile)
        } finally {
            CabinetManager.shredFile(tempFile)
        }
    }

    internal suspend fun materializeForReuse(
        context: Context,
        uri: Uri,
        fileName: String,
        onProgress: (Long) -> Unit = {},
    ): File {
        val size = FileUtils.getFileSize(context, uri)
        CabinetManager.ensureDiskSpace(context, size)
        // 统一放 filesDir：与资源柜同卷，避免 2GB RAR 在 cacheDir 造成双倍空间压力或被系统回收
        val temp = File(context.filesDir, "ext_idx_" + System.nanoTime() + CryptoUtils.TEMP_FILE_MARKER)
        try {
            val input =
                context.contentResolver.openInputStream(uri)
                    ?: throw NotAnArchiveException("Cannot open input stream for $fileName")
            input.use { raw ->
                val counted =
                    object : java.io.FilterInputStream(raw) {
                        override fun read(): Int = super.read().also { if (it >= 0) onProgress(1L) }

                        override fun read(
                            b: ByteArray,
                            off: Int,
                            len: Int,
                        ): Int = super.read(b, off, len).also { if (it > 0) onProgress(it.toLong()) }
                    }
                counted.use { src ->
                    temp.outputStream().use { out -> src.copyTo(out, CabinetManager.ADAPTIVE_BUFFER_SIZE) }
                }
            }
            return temp
        } catch (t: Throwable) {
            CabinetManager.shredFile(temp)
            throw t
        }
    }

    /** 7z 密码错误的表现，见 [SevenZipEntryExtractor.isContentCorruption] */
    internal fun isSevenZContentCorruption(e: Exception): Boolean = SevenZipEntryExtractor.isContentCorruption(e)

    private suspend fun extractRar(
        context: Context,
        file: File,
        password: CharArray?,
        fileName: String,
        _onStatus: (String) -> Unit,
        onEntry: suspend (String, InputStream) -> Unit,
    ) {
        // 是否遇到过加密条目。junrar 用密码错误解出来的乱码去解压，最终抛的是
        // CrcErrorException / RarException（「校验失败」「数据损坏」），与密码无关的
        // 真损坏长得一样，只能靠「这个包确实带加密条目」来区分。
        var sawEncryptedEntry = false
        try {
            Archive(file, password?.let { String(it) }).use { archive ->
                // isPasswordProtected = 加密头 或 任一条目带 ENCRYPTED 标志。
                // 只看 isEncrypted（仅加密头）是不够的，「只加密文件内容」的常见 RAR
                // 会完全不检查，被按普通文件入库。
                if (archive.isPasswordProtected) {
                    // 有密码保护的包一律走 extractFile：它在当前线程解压并把 RarException 抛出来。
                    // getInputStream 把解压丢进后台线程（PipedOutputStream + Executor），
                    // 且把捕获到的 RarException 直接吞掉 —— 密码错误时只会得到一条被截断的
                    // 管道流，内容被静默写坏、外层完全看不到异常。
                    if (password == null) throw EncryptedArchiveException(fileName)
                    for (header in archive.fileHeaders) {
                        if (header.isDirectory) continue
                        coroutineContext.ensureActive()
                        sawEncryptedEntry = true
                        val name = header.fileName ?: "unk"
                        // 先解到临时文件再交给调用方：extractFile 的异常能在这一层抛出，
                        // 密码不对时立刻归回密码框，不会把半截内容当成正确结果入库。
                        val temp = File(context.cacheDir, "rar_entry_" + System.nanoTime())
                        try {
                            temp.outputStream().use { out -> archive.extractFile(header, out) }
                            temp.inputStream().use { onEntry(name, it) }
                        } finally {
                            CabinetManager.shredFile(temp)
                        }
                    }
                } else {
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
            }
        } catch (e: Exception) {
            if (e is EncryptedArchiveException) throw e
            // junrar 的加密相关异常：UnsupportedRarEncryptedException 表示加密头不被支持，
            // InitDeciphererFailedException 表示解密器初始化失败（无密码或密码不对）。
            // 两者都必须回到密码框，不能落到「解压失败」分支把加密包按普通文件入库。
            val n = e.javaClass.name
            if (n.endsWith("UnsupportedRarEncryptedException") ||
                n.endsWith("InitDeciphererFailedException") ||
                e.message?.contains("password", true) == true ||
                e.message?.contains("decipher", true) == true
            ) {
                throw EncryptedArchiveException(fileName)
            }
            // 已提供密码、包内确有加密条目，却仍然解不开：密码不对或数据已损坏。
            //
            // 这里刻意不按异常措辞区分，因为 junrar 的异常几乎都不带 message ——
            // 错误密码抛出的是 RarException(EOFException) 与 CorruptHeaderException(null)，
            // message 全为 null，任何 contains 判据都会落空（照措辞判定会把它归成
            // 「解压失败」，用户输错一次密码后加密 RAR 就被当普通文件存进 others）。
            //
            // 两种成因无法可靠区分，但恢复动作是同一个：回到密码框让用户重试。
            // 这比「按普通文件入库」安全得多 —— 后者会把加密数据当明文资产存进库，
            // 既泄露了形态又让用户以为导入成功。
            if (password != null && sawEncryptedEntry) {
                throw EncryptedArchiveException(fileName)
            }
            throw e
        }
    }

    /**
     * 判定异常是否表示「压缩包被密码保护，需要用户提供密码」。
     *
     * commons-compress 的 ZipFile 打开加密条目时抛的是
     * `UnsupportedZipFeatureException(Feature.ENCRYPTION)`，消息为
     * "Unsupported feature ENCRYPTION used in entry ..."，既不是 PasswordRequiredException，
     * 消息里也没有 password/decrypt —— 漏掉它会让加密 ZIP 被归类成 FAILED，
     * 原包按普通文件入库（进 others），用户从没见到密码输入框。这里按异常类型 + feature 判定，
     * 不依赖容易漂移的异常措辞。声明为 internal 供纯 JVM 单测直接锁定该分支。
     */
    internal fun isPasswordError(e: Exception): Boolean =
        (e is PasswordRequiredException) ||
            (
                e is UnsupportedZipFeatureException &&
                    e.feature == UnsupportedZipFeatureException.Feature.ENCRYPTION
            ) ||
            (
                e.message?.contains(
                    "password",
                    ignoreCase = true,
                ) == true
            ) ||
            (e.message?.contains("decrypt", ignoreCase = true) == true)

    /**
     * 每 1MB 汇报一次进度，降低回调开销
     */
    internal class BatchProgressInputStream(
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
            if (bytesReadSinceLastReport >= 1024 * 1024) {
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
