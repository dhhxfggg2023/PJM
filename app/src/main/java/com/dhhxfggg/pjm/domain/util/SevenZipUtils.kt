package com.dhhxfggg.pjm.domain.util

import android.content.Context
import android.net.Uri
import com.dhhxfggg.pjm.R
import com.github.junrar.Archive
import com.github.junrar.rarfile.FileHeader
import kotlinx.coroutines.ensureActive
import org.apache.commons.compress.PasswordRequiredException
import org.apache.commons.compress.archivers.sevenz.SevenZFile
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
    }

    /**
     * 按扩展名选通道。
     *
     * 认不出的一律走 zip：这是历史行为（`.tar`、`.gz` 这类也走 zip 通道，
     * 由 commons-compress 自己判成「不是压缩包」）。不要在这里改成更「聪明」的猜测 ——
     * 那会让既有分类结果发生位移。
     */
    internal fun formatOf(fileName: String): ArchiveFormat =
        when (FileUtils.getFileExtension(fileName)) {
            "7z" -> ArchiveFormat.SEVEN_Z
            "rar" -> ArchiveFormat.RAR
            else -> ArchiveFormat.ZIP
        }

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

        // 是否已经成功解出过至少一个条目。
        // 判定「不是压缩包」时唯一可靠的信号是「一个条目都没解出来过」：
        // 截断的 zip、CRC 错、不支持的压缩方法都会在中途抛 ZipException/EOFException/
        // IllegalArgumentException，把这些异常一律归类为 NOT_AN_ARCHIVE 是不行的：
        // 调用方会随即把半成品回滚并「按普通文件入库」，失败计数不增加 ——
        // 用户以为解压成功了，库里躺着的却是一个打不开的坏压缩包，而且完全不可发现。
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
                    val format = formatOf(fileName)
                    if (format == ArchiveFormat.RAR) {
                        // RAR 必须整包落临时文件（junrar 只接受 File），
                        // 但**临时文件要放在 filesDir 而不是 cacheDir**（#50）：
                        // cacheDir 与 filesDir 在同一卷上，2GB 的包等于双倍磁盘占用，
                        // 而 filesDir 是资源柜所在目录、必然有足够空间装下这个包。
                        processWithTempFile(appContext, uri, fileName, inCabinetDir = true) { tempFile ->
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
            classifyFailure(extractedEntries, looksLikeArchive(appContext, uri))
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
                    ArchiveSpacePrecheck.precheckSevenZ(context, probeUri, archiveSize, password)
                } catch (e: SevenZipUtils.EncryptedArchiveException) {
                    // 预检只知道「这个包需要密码」，不知道它叫什么；
                    // 补上真实文件名再抛，界面弹的密码框才是这个包的名字。
                    throw EncryptedArchiveException(fileName)
                }
                extract7z(context, channel, password, fileName, onStatus, onProgress, onEntry)
            }
            ArchiveFormat.RAR -> {
                val file = rarFile ?: throw NotAnArchiveException("RAR 需要先落临时文件: $fileName")
                // RAR 的展开体积由文件头声明，直接读；读不到就跳过预检（真正写盘时还有一道）。
                ArchiveSpacePrecheck.precheckDeclared(context, ArchiveSpacePrecheck.declaredRarSize(file))
                extractRar(context, file, password, fileName, onStatus, onEntry)
            }
            ArchiveFormat.ZIP -> extractZip(context, channel, password, fileName, onStatus, onProgress, onEntry)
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
                dispatch(
                    appContext,
                    fis.channel,
                    file.length(),
                    file,
                    format,
                    localPassword,
                    displayName,
                    // 本地文件同样能给预检提供独立的探测来源（另开一个流读条目表）
                    Uri.fromFile(file),
                    onStatus,
                    onProgress,
                    countingEntry,
                )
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
            ZipFile(channel, null, null, true).use { zipFile ->
                // 分卷 zip 与普通 zip 用同一套预检口径：按条目表声明的真实展开体积。
                precheckZip(appContext, zipFile, channel.size())
                readZipEntries(appContext, zipFile, onStatus, onProgress, countingEntry)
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
        val head = ByteArray(8)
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
    private fun looksLikeArchive(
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
    private fun looksLikeArchiveFile(file: File): Boolean {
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
    }

    /**
     * 把解压中途的异常归类成 [ExtractOutcome]。
     *
     * 只有「一个条目都没解出来过」且异常形态像格式错误时，才允许调用方回退成普通文件入库；
     * 已经解出过内容再失败，一律是「解压中途失败」，必须计入失败让用户知道。
     * 声明为 internal 供纯 JVM 单测直接验证分类规则。
     */
    internal fun classifyFailure(
        extractedEntries: Int,
        looksLikeArchive: Boolean,
    ): ExtractOutcome =
        if (extractedEntries == 0 && !looksLikeArchive) {
            ExtractOutcome.NOT_AN_ARCHIVE
        } else {
            ExtractOutcome.FAILED
        }

    /** 判断异常是否表示「该文件根本不是有效压缩包」 */
    internal fun isNotArchiveError(e: Exception): Boolean =
        e is NotAnArchiveException ||
            e is java.util.zip.ZipException ||
            e is java.io.EOFException ||
            e is IllegalArgumentException ||
            e.message?.contains("not a valid", ignoreCase = true) == true ||
            e.message?.contains("Bad signature", ignoreCase = true) == true ||
            // commons-compress 在「文件根本不是 zip」时抛的是裸 IOException，而不是 ZipException：
            // 消息形如 "Error reading Zip content from null"（ZipFile 构造期读 End-Of-Central-Directory 失败）。
            // 只认 ZipException 是不行的：「把 .txt 改名成 .zip 分享进来」这类再常见不过的输入
            // 会被判成 FAILED —— 用户的普通文件直接入库失败，还收到一条「解压失败」提示。
            // 只匹配这一族措辞，不能把所有 IOException 都放进来：真正的磁盘错误必须仍然算失败。
            e.message?.contains("Error reading Zip content", ignoreCase = true) == true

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
        // 膨胀比与绝对上限的判定统一由 ArchiveSpacePrecheck 持有，
        // 免得 zip 与 7z 两处各判一次、口径迟早漂移。
        val required = ArchiveSpacePrecheck.requiredSpaceFor(declaredTotal, archiveSize)
        if (required == null) throw InsufficientStorageException(context)
        CabinetManager.ensureDiskSpace(context, required)
    }

    /**
     * 把压缩包整包落到临时文件后交给 [block] 处理。
     *
     * [inCabinetDir] 为 true 时临时文件放在 filesDir（资源柜所在卷）而不是 cacheDir：
     * 2GB 的 RAR 包在 cacheDir 里等于双倍磁盘占用 ——
     * 解压产物最终也要写进 filesDir，放在同一卷上才不会出现「解压到一半空间不够」（#50）。
     */
    private suspend fun processWithTempFile(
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

    private suspend fun extract7z(
        context: Context,
        channel: FileChannel,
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
            val builder = SevenZFile.builder().setSeekableByteChannel(channel)
            password?.let { builder.setPassword(it) }
            builder.get().use { s7f ->
                var entry = s7f.nextEntry
                while (entry != null) {
                    coroutineContext.ensureActive()
                    if (!entry.isDirectory) {
                        // 条目头里声明了 AES256SHA256 就是「有密码才解得开」，与是否已给密码无关。
                        // 7z 的加密只覆盖内容流、条目头照常可读，所以必须在这里主动拦下。
                        // 只在还没有密码时拦下：已给密码就继续读，密码对不对由下面的
                        // 内容损坏判据决定（否则正确密码也会被反复要求输入）。
                        if (isSevenZEntryEncrypted(entry)) {
                            sawEncryptedEntry = true
                            if (password == null) throw EncryptedArchiveException(fileName)
                        }
                        onStatus(context.getString(R.string.status_extracting, entry.name))
                        val entryStream = s7f.getInputStream(entry)
                        val progressStream = BatchProgressInputStream(entryStream, onProgress)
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
                            throw EncryptedArchiveException(fileName)
                        }
                    }
                    entry = s7f.nextEntry
                }
            }
        } catch (e: Exception) {
            if (e is EncryptedArchiveException) throw e
            // 密码错误时 7z 不报「密码错」，而是把解密出的乱码喂给 LZMA2，
            // 抛出 org.tukaani.xz.CorruptedInputException("Compressed data is corrupt")。
            // 已提供密码却出现内容损坏，只能是密码不对：必须回到密码框重试，
            // 不能报「解压失败」把加密包按原文件入库。
            if (password != null && sawEncryptedEntry && isSevenZContentCorruption(e)) throw EncryptedArchiveException(fileName)
            if (isPasswordError(e)) throw EncryptedArchiveException(fileName)
            throw e
        }
    }

    /**
     * 条目是否被 7z 的 AES256SHA256 加密。
     *
     * 7z 把加密记录在条目内容方法链里（AES256SHA256 作为最后一道），条目头本身不加密，
     * 因此 SevenZFile 能正常枚举条目、正常调用 getInputStream，只有在真正读内容时才失败。
     */
    private fun isSevenZEntryEncrypted(entry: org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry): Boolean =
        entry.contentMethods?.any {
            it.method == org.apache.commons.compress.archivers.sevenz.SevenZMethod.AES256SHA256
        } == true

    /**
     * 7z 密码错误的表现：解密出乱码后交给压缩解码器，抛出内容损坏类异常。
     *
     * 错误密码多数得到 org.tukaani.xz.CorruptedInputException: Compressed data is corrupt，
     * 少数乱码恰好骗过 LZMA2，改由条目的校验和把关，抛
     * IOException("Checksum verification failed.")（commons-compress 的
     * ChecksumVerifyingInputStream）。两种消息都没有 password/decrypt，
     * 只按旧措辞会漏掉后者，把加密包判成「解压失败」按原文件入库。
     */
    internal fun isSevenZContentCorruption(e: Exception): Boolean {
        if (e.javaClass.name.startsWith("org.tukaani.xz.")) return true
        val msg = e.message.orEmpty()
        return msg.contains("Compressed data is corrupt", ignoreCase = true) ||
            msg.contains("Corrupted", ignoreCase = true) ||
            msg.contains("range coder", ignoreCase = true) ||
            msg.contains("RangeCoder", ignoreCase = true) ||
            msg.contains("Checksum verification failed", ignoreCase = true)
    }

    /**
     * ZIP 解压：普通包走 commons-compress（保留它对损坏/非 zip 内容的健壮分类），
     * 带密码重试时走 zip4j —— commons-compress 1.27 的 ZipFile 根本不支持加密解压
     * （构造器第三个 String 是字符集名，传密码得到的是 UnsupportedCharsetException；
     *  遇加密条目无条件抛 UnsupportedZipFeatureException，既不弹密码框还把包按普通文件入库）。
     * 首次无密码尝试遇到加密条目抛 EncryptedArchiveException 触发密码弹窗；
     * 用户输入密码重试后由 zip4j 真正解开（支持 ZipCrypto/AES，自带 CRC 校验）。
     */
    private suspend fun extractZip(
        context: Context,
        channel: FileChannel,
        password: CharArray?,
        fileName: String,
        onStatus: (String) -> Unit,
        onProgress: (Long) -> Unit,
        onEntry: suspend (String, InputStream) -> Unit,
    ) {
        if (password != null) {
            extractZipWithPassword(context, channel, password, fileName, onStatus, onProgress, onEntry)
            return
        }
        try {
            ZipFile(channel, null, null, true).use { zipFile ->
                precheckZip(context, zipFile, channel.size())
                readZipEntries(context, zipFile, onStatus, onProgress, onEntry)
            }
        } catch (e: Exception) {
            if (isPasswordError(e)) throw EncryptedArchiveException(fileName)
            throw e
        }
    }

    /**
     * 逐个条目读出 zip 内容并做 CRC 校验。
     *
     * 抽成独立函数是为了让「普通 zip」与「PKZIP 分卷」共用同一段条目逻辑：
     * 分卷那条路径的 `ZipFile` 建在 `ZipSplitReadOnlySeekableByteChannel` 之上，
     * 但条目遍历、CRC 校验、进度包装必须与普通包一模一样 ——
     * 复制一份迟早会漂移成「分卷解出来的文件不校验 CRC」。
     */
    private suspend fun readZipEntries(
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
                zipFile.getInputStream(entry).use { input ->
                    onStatus(context.getString(R.string.status_extracting, entry.name))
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
                    onEntry(entry.name, BatchProgressInputStream(nonClosing, onProgress))
                    val sink = ByteArray(DEFAULT_SINK_SIZE)
                    while (nonClosing.read(sink, 0, sink.size) != -1) { }
                    val expected = entry.crc
                    if (expected >= 0 && crc.value != expected) {
                        throw java.util.zip.ZipException(
                            "CRC 校验失败（数据已损坏）: " + entry.name +
                                " 期望=" + java.lang.Long.toHexString(expected) +
                                " 实际=" + java.lang.Long.toHexString(crc.value),
                        )
                    }
                }
            }
        }
    }

    /** 带密码的 ZIP 解压：zip4j 流式支持 ZipCrypto/AES，自带 CRC 校验 */
    private suspend fun extractZipWithPassword(
        context: Context,
        channel: FileChannel,
        password: CharArray,
        fileName: String,
        onStatus: (String) -> Unit,
        onProgress: (Long) -> Unit,
        onEntry: suspend (String, InputStream) -> Unit,
    ) {
        try {
            channel.position(0L)
            net.lingala.zip4j.io.inputstream
                .ZipInputStream(
                    java.nio.channels.Channels
                        .newInputStream(channel),
                    password,
                ).use { zip ->
                    var header = zip.nextEntry
                    while (header != null) {
                        coroutineContext.ensureActive()
                        if (!header.isDirectory) {
                            onStatus(context.getString(R.string.status_extracting, header.fileName))
                            val nonClosing =
                                object : java.io.FilterInputStream(zip) {
                                    override fun close() {}
                                }
                            onEntry(header.fileName, BatchProgressInputStream(nonClosing, onProgress))
                            val sink = ByteArray(DEFAULT_SINK_SIZE)
                            while (nonClosing.read(sink, 0, sink.size) != -1) { }
                        }
                        header = zip.nextEntry
                    }
                }
        } catch (e: Exception) {
            if (isZip4jPasswordError(e)) throw EncryptedArchiveException(fileName)
            throw e
        }
    }

    /** zip4j 密码错误识别：空/错密码、AES 解密失败等 */
    private fun isZip4jPasswordError(e: Exception): Boolean {
        if (e is net.lingala.zip4j.exception.ZipException) {
            val type = e.type?.name ?: ""
            val msg = e.message.orEmpty()
            if (type.contains("PASSWORD", true) ||
                msg.contains("password", true) ||
                msg.contains("decrypt", true)
            ) {
                return true
            }
        }
        return false
    }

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
     * 统计已读字节数的包装流。
     *
     * 用于校验 7z 加密条目是否被正确解开：AES 解密本身不校验密码，
     * 密码错误时会解出一段长度不符的乱码。比对实际读出的字节数与条目声明的大小，
     * 是唯一不依赖下游解码器抛异常的判据。
     */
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
