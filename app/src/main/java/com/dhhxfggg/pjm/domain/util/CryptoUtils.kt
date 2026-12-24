package com.dhhxfggg.pjm.domain.util

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.zip.Zip64Mode
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PushbackInputStream
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.util.zip.Deflater

/**
 *
 */
object CryptoUtils {
    private const val TAG = "CryptoUtils"

    /** 容器魔数：字节序列 P J M \x01 */
    const val FILE_MAGIC = 0x504A4D01

    /** 容器头里 magic 的长度（字节） */
    private const val MAGIC_SIZE = 4

    /** 识别容器头时需要预读的字节数：magic(4) + 可能的版本字节(1) */
    private const val HEADER_PEEK_SIZE = MAGIC_SIZE + 1

    /**
     *
     * - 0x03（当前）：`magic(4) + version(1)`，密钥流位置从 5 起，取字节方式为 [KeyStreamMode.MODULO]
     *
     * 判别方式见 [detectContainerHeader]：哪种模式能解出 [FILE_MAGIC] 即该容器的模式
     * （两种模式不可能同时命中）；第 5 字节解出 `'P'` 说明它属于 ZIP 流（历史布局），
     * 否则是版本号。
     *
     * 读端兼容全部版本（见 [openPjmContent]）。0x03 容器无法被 1.9.3 及更早版本打开。
     */
    const val CONTAINER_VERSION: Byte = 0x03

    /** ZIP 本地文件头首字节 'P'，用于区分历史布局 */
    private const val ZIP_HEADER_FIRST_BYTE = 0x50.toByte()

    /**
     * 密钥流取字节方式。
     *
     * 密钥为 34 字节，正确取值应为 `pos % 34`。
     * `x and (n-1)` 只有在 n 是 2 的幂时才等价于取模，34 不是：`pos and 33` 只保留第 0、5 位，
     * 下标仅落在 {0, 1, 32, 33}，34 个密钥字节里实际只有 3 个字符参与运算。
     * 历史容器按该方式写入，解密必须沿用 [LEGACY_MASK]。
     */
    enum class KeyStreamMode {
        /** 历史行为：`keyIndex = pos and (keyLen - 1)`；仅用于解开历史容器 */
        LEGACY_MASK,

        /** 正确行为：`keyIndex = pos % keyLen`，34 个密钥字节全部参与；0x03 起的容器使用本模式 */
        MODULO,
    }

    /** 容器头解析结果 */
    private class ContainerHeader(
        val mode: KeyStreamMode,
        /** ZIP 数据的起始密钥流位置：4 = 历史布局，5 = 带版本字节 */
        val zipStart: Long,
    )

    /**
     * 容器写入的临时文件标记：临时路径为 `<目标路径>` + 本标记 + 毫秒数。
     *
     * 临时文件必须与正式容器同目录（同分区才能原子 rename），因此会被全量同步与命名迁移的
     * 目录扫描看到。进程在写盘途中被杀时它不会被清理，而 `getFileExtension("X.pjm.1.tmp_123")`
     * 返回 "pjm"，半成品会作为正式资产出现在文件柜里并可被分享。
     * 扫描侧统一用本标记过滤，启动时再清一次。
     */
    internal const val TEMP_FILE_MARKER = ".tmp_"

    private val BUFFER_SIZE get() = CabinetManager.ADAPTIVE_BUFFER_SIZE
    private val XOR_KEY = "dhhxfggg_is_the_best_pjm_key_fixed".toByteArray(StandardCharsets.UTF_8)

    /** 历史 mask 模式的掩码（= keyLen - 1）；不是取模，只在 [KeyStreamMode.LEGACY_MASK] 下使用 */
    private val KEY_SIZE_MASK: Long get() = (XOR_KEY.size - 1).toLong()

    private var isNativeAvailable = false

    init {
        try {
            System.loadLibrary("pjm")
            isNativeAvailable = true
        } catch (e: UnsatisfiedLinkError) {
            PjmLogger.w(TAG, "Native library 'libpjm.so' not found. Falling back to Kotlin implementation.")
        } catch (e: Throwable) {
            PjmLogger.e(TAG, "Unexpected error loading native library", e)
        }
    }

    private external fun transformBytesNative(
        data: ByteArray,
        off: Int,
        len: Int,
        key: ByteArray,
        startPos: Long,
        mode: Int,
    )

    /**
     * 就地对字节做 XOR 变换，优先走 JNI 实现。
     *
     * @param b 待变换的字节数组
     * @param off 数组内起始下标
     * @param len 变换长度
     * @param startIndex 数据流中的全局位置，用于对齐密钥流
     * @param mode 密钥流取字节方式；解历史容器必须用 [KeyStreamMode.LEGACY_MASK]
     *
     * ### 回退契约
     * native 一旦开始写 [b]，就**不得再抛异常**：下面的 catch 会在同一块 buffer 上
     * 再跑一遍 Kotlin 变换，已经异或过的前缀会被异或回去。当前 native 实现把所有
     * 校验（空数组、越界、未知 mode、GetPrimitiveArrayCritical 失败）都放在写循环之前，
     * 满足这条契约；以后往临界区里加任何可能抛异常的操作，都必须先改成写临时 buffer。
     */
    private fun transformBytesInPlace(
        b: ByteArray,
        off: Int,
        len: Int,
        startIndex: Long,
        mode: KeyStreamMode,
    ) {
        // 单字节走 Kotlin 快路径：ZipArchiveOutputStream 会混用 write(int) 与 write(byte[],off,len)，
        // 逐字节一次 JNI 往返的开销比异或本身高一个数量级。
        // 语义与 native 一致：LEGACY_MASK 用 pos & mask，MODULO 用 pos % keyLen。
        if (len == 1) {
            val keyIndex =
                when (mode) {
                    KeyStreamMode.LEGACY_MASK -> (startIndex and KEY_SIZE_MASK).toInt()
                    KeyStreamMode.MODULO -> (startIndex % XOR_KEY.size).toInt()
                }
            b[off] = (b[off].toInt() xor XOR_KEY[keyIndex].toInt()).toByte()
            return
        }
        if (isNativeAvailable) {
            try {
                transformBytesNative(b, off, len, XOR_KEY, startIndex, mode.ordinal)
                return
            } catch (e: Throwable) {
                PjmLogger.e(TAG, "Native transformation failed, disabling JNI", e)
                isNativeAvailable = false
            }
        }

        transformBytesKotlinInPlace(b, off, len, startIndex, mode)
    }

    /**
     * Kotlin 实现，刻意写成最直白的形式便于人工审计。
     *
     * 与 native 的「铺密钥流块 + 64 位异或」数学等价（同一位置使用同一密钥字节）。
     * 抽成独立函数是为了让设备端 parity 测试能直接比对两条路径，
     * 而不必依赖 `isNativeAvailable` 的私有状态。
     */
    internal fun transformBytesKotlinInPlace(
        b: ByteArray,
        off: Int,
        len: Int,
        startIndex: Long,
        mode: KeyStreamMode,
    ) {
        val keyLen = XOR_KEY.size
        var currentPos = startIndex
        when (mode) {
            KeyStreamMode.LEGACY_MASK -> {
                val mask = KEY_SIZE_MASK
                for (i in 0 until len) {
                    val keyIndex = (currentPos and mask).toInt()
                    b[off + i] = (b[off + i].toInt() xor XOR_KEY[keyIndex].toInt()).toByte()
                    currentPos++
                }
            }

            KeyStreamMode.MODULO -> {
                var keyIndex = (currentPos % keyLen).toInt()
                for (i in 0 until len) {
                    b[off + i] = (b[off + i].toInt() xor XOR_KEY[keyIndex].toInt()).toByte()
                    if (++keyIndex == keyLen) keyIndex = 0
                }
            }
        }
    }

    /** 直接调用 JNI 实现，供设备端 parity 测试确认 native 真的可用（不吞异常、不回退）。 */
    internal fun transformBytesNativeForTest(
        b: ByteArray,
        off: Int,
        len: Int,
        startIndex: Long,
        mode: KeyStreamMode,
    ) {
        transformBytesNative(b, off, len, XOR_KEY, startIndex, mode.ordinal)
    }

    /** 返回 XOR 密钥的副本 */
    fun getXorKey(): ByteArray = XOR_KEY.copyOf()

    /**
     * 把一组 URI 加密成单个容器文件。
     *
     * 先写同目录临时文件再 rename，保证落盘要么完整、要么不存在。
     * 取消异常原样上抛，其余异常收敛为 [Result.failure]。
     */
    suspend fun encryptUris(
        context: Context,
        inputUris: List<Uri>,
        outputPath: String,
        isCancelled: () -> Boolean = { false },
        onProgress: (Float) -> Unit = {},
    ): Result<Unit> =
        withContext(CabinetManager.PjmDispatchers.Crypto) {
            // 不能用 runCatching：它会把 CancellationException 一并吞成 Result.failure，
            // 破坏结构化并发。取消异常必须原样上抛。
            try {
                val totalSize = inputUris.sumOf { FileUtils.getFileSize(context, it) }.coerceAtLeast(1L)
                CabinetManager.ensureDiskSpace(context, totalSize)

                val finalFile = File(outputPath)
                val tmpFile = File("$outputPath$TEMP_FILE_MARKER${System.currentTimeMillis()}")

                try {
                    tmpFile.parentFile?.mkdirs()
                    FileOutputStream(tmpFile).use { fos ->
                        var streamPos = 0L
                        // 新容器统一使用 MODULO 模式（34 个密钥字节全部参与）。
                        val mode = KeyStreamMode.MODULO
                        // 「不许用 legacy 写新容器」（#12）在这里断言，而不是在 native 里。
                        //
                        // legacy 的 `pos & (keyLen-1)` 在 34 字节密钥下只有 3 个密钥字节真正参与运算，
                        // 写出去的容器等于弱加密。约束属于**写路径**语义，只有这里知道自己在写新容器；
                        // native 拿不到读写语义，曾在这里加断言，结果把**读历史容器**的必经路径也堵死了。
                        check(mode != KeyStreamMode.LEGACY_MASK) {
                            "写新容器必须使用 MODULO：LEGACY_MASK 在 34 字节密钥下只用了 3 个密钥字节"
                        }
                        // 复用同一块 scratch 缓冲：写入前必须把调用方字节拷出再原地变换，
                        // 不能污染调用方缓冲区。逐次分配会累积垃圾：NO_COMPRESSION 路径下
                        // ZipArchiveOutputStream 常按 1MB 批量写，每次 write 分配 1MB 会造成明显 GC 尖峰。
                        // 变换后缓冲里是密文，因此无需逐次清零。
                        var scratch = ByteArray(0)
                        // 单字节写入复用同一块缓冲，避免每次 write(int) 都分配数组
                        val singleByte = ByteArray(1)

                        val xorWrapper =
                            object : FilterOutputStream(fos) {
                                // 单字节写入必须与批量写入走同一个变换路径（transformBytesInPlace）。
                                // ZipArchiveOutputStream 会混用 write(int) 与 write(byte[],off,len)，
                                // 两条路径若采用不同的密钥下标算法，同一容器内部分字节将无法解开。
                                override fun write(b: Int) {
                                    singleByte[0] = (b and 0xFF).toByte()
                                    transformBytesInPlace(singleByte, 0, 1, streamPos, mode)
                                    out.write(singleByte[0].toInt() and 0xFF)
                                    streamPos++
                                }

                                override fun write(
                                    b: ByteArray,
                                    off: Int,
                                    len: Int,
                                ) {
                                    if (len <= 0) return
                                    if (scratch.size < len) scratch = ByteArray(len)
                                    System.arraycopy(b, off, scratch, 0, len)
                                    transformBytesInPlace(scratch, 0, len, streamPos, mode)
                                    out.write(scratch, 0, len)
                                    streamPos += len.toLong()
                                }

                                /**
                                 * 只 flush，不向下传播 close。
                                 *
                                 * `ZipArchiveOutputStream.close()` 会一路关闭到最底层的 FileOutputStream，
                                 * 迫使 fsync 提前到 close 之前执行；此时 ZIP 中央目录仍压在缓冲里，
                                 * fsync 只同步了半成品，断电或进程被杀后容器缺中央目录、无法解密。
                                 * 阻断 close 传播后由外层 use 统一关闭 fos，即可在整条链路 flush 完成后 fsync。
                                 */
                                override fun close() {
                                    flush()
                                }
                            }

                        val magicBuffer = ByteBuffer.allocate(MAGIC_SIZE).putInt(FILE_MAGIC).array()
                        xorWrapper.write(magicBuffer)
                        // 写入布局：magic(4) + version(1) + XOR 后的 ZIP，密钥流位置从 5 起。
                        // 版本字节本身也参与异或，且与 ZIP 共用连续密钥流，读端按同一规则解出。
                        xorWrapper.write(byteArrayOf(CONTAINER_VERSION))

                        ZipArchiveOutputStream(BufferedOutputStream(xorWrapper as OutputStream, BUFFER_SIZE)).use { zos ->
                            zos.setUseZip64(Zip64Mode.AsNeeded)
                            zos.encoding = "UTF-8"
                            val buffer = CabinetManager.acquireBuffer()
                            var processedBytes = 0L
                            // 进度按 1% 步进上报，每个文件最多 100 次：
                            // 按块回调会让 GB 级文件产生上千次 StateFlow 更新与界面重组
                            var lastReported = 0f
                            try {
                                for (uri in inputUris) {
                                    // 用户点进度条 × 时尽快停下（每个文件边界检查一次）
                                    if (isCancelled()) throw kotlinx.coroutines.CancellationException("encrypt cancelled")
                                    val fileName = FileUtils.getFileName(context, uri)
                                    val entry = ZipArchiveEntry(fileName)
                                    zos.setLevel(if (FileUtils.shouldCompress(fileName)) Deflater.BEST_SPEED else Deflater.NO_COMPRESSION)
                                    zos.putArchiveEntry(entry)
                                    // URI 失效或权限被撤时 openInputStream 返回 null，必须抛异常：
                                    // 静默跳过会让容器少一个文件却仍报成功
                                    val fis =
                                        context.contentResolver.openInputStream(uri)
                                            ?: throw IOException("Cannot open input stream for $uri")
                                    fis.use {
                                        var len: Int
                                        while (fis.read(buffer).also { len = it } > 0) {
                                            // 单个大文件拷贝期间也要能取消，不必等到文件边界
                                            if (isCancelled()) throw kotlinx.coroutines.CancellationException("encrypt cancelled")
                                            zos.write(buffer, 0, len)
                                            processedBytes += len
                                            val fraction = (processedBytes.toFloat() / totalSize).coerceIn(0f, 1f)
                                            if (fraction - lastReported >= 0.01f) {
                                                lastReported = fraction
                                                onProgress(fraction)
                                            }
                                        }
                                    }
                                    zos.closeArchiveEntry()
                                }
                                zos.finish()
                                if (lastReported < 1f) onProgress(1f)
                            } finally {
                                // 缓冲里是待写盘的用户明文，归池前显式擦除
                                CabinetManager.releaseBuffer(buffer, secure = true)
                            }
                        }
                        // fsync 必须放在 ZIP 输出流关闭之后：close 会把中央目录从缓冲中冲出
                        // （xorWrapper 不传播 close，fos 仍可用），此刻 tmpFile 才是完整容器，
                        // 也只有此刻 fsync 才能保证断电可恢复。
                        xorWrapper.flush()
                        fos.fd.sync()
                    }

                    // 绝不先删旧文件再改名：rename 失败（ENOSPC、EPERM、跨设备）时旧容器已被销毁、
                    // 新的又只剩临时文件，两边全丢且不可恢复。
                    // 同分区 rename 本身即原子覆盖，失败时才退化为「删旧再改名」。
                    if (!tmpFile.renameTo(finalFile)) {
                        val backupFile = File(finalFile.parentFile, finalFile.name + ".bak-" + System.nanoTime())
                        val movedOld = finalFile.exists() && finalFile.renameTo(backupFile)
                        try {
                            if (!tmpFile.renameTo(finalFile)) throw IOException("Failed to finalize file: rename failed")
                            if (movedOld) backupFile.delete()
                        } catch (e: Throwable) {
                            if (movedOld && !finalFile.exists()) backupFile.renameTo(finalFile)
                            throw e
                        }
                    }
                    PjmLogger.i(TAG, "Successfully encrypted ${inputUris.size} files to $outputPath")
                } catch (e: Exception) {
                    CabinetManager.shredFile(tmpFile)
                    PjmLogger.e(TAG, "Encryption failed for $outputPath", e)
                    throw e
                }
                Result.success(Unit)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                Result.failure<Unit>(e)
            }
        }

    /**
     * 解析容器头：判定密钥流模式与 ZIP 起点。
     *
     * 判定方式：用两种模式各解一遍前 5 字节，能解出 [FILE_MAGIC] 的即为该容器的模式。
     * 两种模式不可能同时命中：位置 2、3 在 [KeyStreamMode.LEGACY_MASK] 下取 `KEY[0]`/`KEY[1]`（'d'/'h'），
     * 在 [KeyStreamMode.MODULO] 下取 `KEY[2]`/`KEY[3]`（'h'/'x'），都不可能等于魔数的 0x4D、0x01。
     *
     * 第 5 字节解出 `'P'`(0x50) 说明它属于 ZIP 流（历史布局，ZIP 起点 4），否则它是版本字节（起点 5）。
     *
     * @return 解析结果；不是 PJM 容器时返回 null
     */
    private fun detectContainerHeader(head: ByteArray): ContainerHeader? {
        if (head.size < HEADER_PEEK_SIZE) return null
        for (mode in KeyStreamMode.entries) {
            val decoded = head.copyOf(HEADER_PEEK_SIZE)
            transformBytesInPlace(decoded, 0, HEADER_PEEK_SIZE, 0L, mode)
            if (ByteBuffer.wrap(decoded).int != FILE_MAGIC) continue
            val zipStart =
                if (decoded[MAGIC_SIZE] == ZIP_HEADER_FIRST_BYTE) {
                    MAGIC_SIZE.toLong()
                } else {
                    HEADER_PEEK_SIZE.toLong()
                }
            return ContainerHeader(mode, zipStart)
        }
        return null
    }

    /**
     * 识别 PJM 容器头，并把输入流对齐到 ZIP 起点。
     *
     * 兼容全部历史布局（见 [CONTAINER_VERSION]）：
     * - 无版本字节：`magic(4)` 之后直接是 XOR 后的 ZIP，密钥流位置从 4 起，模式为 LEGACY_MASK
     * - 有版本字节：`magic(4) + version(1)`，密钥流位置从 5 起，0x03 起为 MODULO
     *
     * @param input 容器原始流（未解密）；调用方若依赖 mark/reset 回退需自行 mark
     * @return 已对齐到 ZIP 起点并按正确位置与模式解密的流；
     *   不是 PJM 容器（魔数不符或长度不足）时返回 null。此时调用方应自行 reset，
     *   因为返回 null 前可能已从 [input] 读过若干字节。
     */
    fun openPjmContent(input: InputStream): InputStream? {
        val pbin = input as? PushbackInputStream ?: PushbackInputStream(input, HEADER_PEEK_SIZE)
        val head = ByteArray(HEADER_PEEK_SIZE)
        var read = 0
        while (read < head.size) {
            val n = pbin.read(head, read, head.size - read)
            if (n <= 0) break
            read += n
        }
        if (read < HEADER_PEEK_SIZE) return null

        val header = detectContainerHeader(head) ?: return null
        if (header.zipStart == MAGIC_SIZE.toLong()) {
            // 第 5 字节属于 ZIP 流，必须原样退回给 ZIP 读取器；
            // unread 的是原始密文字节，随后由 createXorStream 在位置 4 重新解密
            pbin.unread(head[MAGIC_SIZE].toInt() and 0xFF)
        }
        return createXorStream(pbin, header.zipStart, header.mode)
    }

    /**
     * 解密容器并逐条目回调。
     *
     * 任一容器解密失败都会向上抛出，由调用方按失败处理；单个容器的条目流在回调返回后失效。
     *
     * @param uris 指向容器文件的 URI 列表
     * @param onEntry 每个条目的回调，入参为条目名与可读流
     */
    suspend fun decryptPjmToEntries(
        context: Context,
        uris: List<Uri>,
        onEntry: suspend (String, InputStream) -> Unit,
    ) = withContext(CabinetManager.PjmDispatchers.Crypto) {
        for (uri in uris) {
            currentCoroutineContext().ensureActive()
            try {
                context.contentResolver.openInputStream(uri)?.use { fis ->
                    // 容器头解析统一走 openPjmContent：各处手写「读 4 字节比魔数」会漏掉版本字节的对齐
                    val zipStream = openPjmContent(fis)
                    if (zipStream == null) {
                        PjmLogger.e(TAG, "不是有效的 PJM 容器（魔数不符或文件过短）: $uri")
                        return@use
                    }

                    // 必须允许 stored entry 带 data descriptor：加密端对已压缩格式（图片、视频等）
                    // 使用 Deflater.NO_COMPRESSION，而底层输出流不可 seek，ZipArchiveOutputStream 会为
                    // stored entry 写 data descriptor；默认构造会读失败或错位，解出损坏文件。
                    ZipArchiveInputStream(zipStream, "UTF-8", true, true).use { zis ->
                        var entry: ZipArchiveEntry?
                        while (zis.nextEntry.also { entry = it } != null) {
                            currentCoroutineContext().ensureActive()
                            // zis 由本函数持有并在 use 结束时关闭。消费方（如 digestFileToEntity）
                            // 会在 finally 里关闭传入流，直接传 zis 会让从第二个条目起读不到，
                            // 多条目容器只会导入第一个。因此包一层禁止关闭的 wrapper。
                            val nonClosing =
                                object : java.io.FilterInputStream(zis) {
                                    override fun close() {}
                                }
                            entry?.name?.let { onEntry(it, nonClosing) }
                        }
                    }
                }
            } catch (e: Exception) {
                // 异常必须上抛由调用方按失败处理：只记日志会把部分成功伪装成全成功
                PjmLogger.e(TAG, "Decryption failed for $uri", e)
                throw e
            }
        }
    }

    /**
     * 按内容判断是否为 PJM 容器：读取头部、按容器自身的版本与模式解密后比对魔数。
     *
     * 不能用文件名判断：分享场景的 content URI 经常拿不到正确文件名。
     * 与 [openPjmContent] 共用 [detectContainerHeader]，新旧算法的容器都能识别。
     */
    suspend fun isPjmUri(
        context: Context,
        uri: Uri,
    ): Boolean =
        withContext(kotlinx.coroutines.Dispatchers.IO) {
            try {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    val header = ByteArray(HEADER_PEEK_SIZE)
                    var read = 0
                    while (read < header.size) {
                        val n = input.read(header, read, header.size - read)
                        if (n <= 0) break
                        read += n
                    }
                    if (read < MAGIC_SIZE) return@use false
                    detectContainerHeader(header) != null
                } ?: false
            } catch (_: Exception) {
                false
            }
        }

    /**
     * 构造即时解密的输入流包装。
     *
     * @param inputStream 源流
     * @param initialPos 密钥流起始位置
     * @param mode 密钥流取字节方式，必须与写入该数据时的模式一致
     * @return 边读边解密的 [InputStream]
     */
    fun createXorStream(
        inputStream: InputStream,
        initialPos: Long = 0L,
        mode: KeyStreamMode = KeyStreamMode.MODULO,
    ): InputStream {
        return object : FilterInputStream(inputStream) {
            private var pos = initialPos

            // 单字节读取复用缓冲：read() 逐字节时避免每次分配
            private val single = ByteArray(1)

            // 单字节读取与批量读取必须走同一个变换路径（transformBytesInPlace），
            // 与加密端 write(int) 和 write(byte[],off,len) 严格对称，否则混合读写时部分字节解不开
            override fun read(): Int {
                val b = super.read()
                if (b == -1) return -1
                single[0] = b.toByte()
                transformBytesInPlace(single, 0, 1, pos, mode)
                pos++
                return single[0].toInt() and 0xFF
            }

            override fun read(
                b: ByteArray,
                off: Int,
                len: Int,
            ): Int {
                val n = super.read(b, off, len)
                if (n > 0) {
                    transformBytesInPlace(b, off, n, pos, mode)
                    pos += n.toLong()
                }
                return n
            }

            /**
             * 必须覆写 skip()。
             *
             * `FilterInputStream.skip()` 直接委托给底层流，既不读取字节也不经过 read()，
             * 导致位置计数不前进而底层流已跳过；此后每次 read() 都会用错密钥流位置解密。
             * 这里退化为「读入后丢弃」，保证位置与底层流同步，代价是跳过 N 字节要真读 N 字节。
             */

            override fun skip(n: Long): Long {
                if (n <= 0) return 0
                val buf = ByteArray(minOf(n, SKIP_CHUNK).toInt())
                var remaining = n
                var skipped = 0L
                while (remaining > 0) {
                    val want = minOf(remaining, buf.size.toLong()).toInt()
                    val read = read(buf, 0, want)
                    if (read <= 0) break
                    skipped += read
                    remaining -= read
                }
                return skipped
            }

            /**
             * 明确不声明 mark 支持。
             *
             * FilterInputStream 会把 mark/reset 透传给底层流，reset() 会让数据回退而位置不倒退，
             * 此后所有字节都用错密钥流位置解密：能读出数据，内容全错。
             */
            override fun markSupported(): Boolean = false
        }
    }

    /** skip() 的分块大小（1MB，与全局缓冲一致） */
    private const val SKIP_CHUNK = 1024L * 1024L
}
