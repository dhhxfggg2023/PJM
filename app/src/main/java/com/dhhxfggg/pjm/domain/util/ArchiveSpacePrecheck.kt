package com.dhhxfggg.pjm.domain.util

import android.content.Context
import android.net.Uri
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import java.io.File

/**
 * 压缩包解压前的**空间预检**：算清楚「要预留多少空间」，并拦住压缩炸弹。
 *
 * ### 为什么单独拆出来
 *
 * 预检的**口径**是这个文件的核心：它决定「一个 7z 能不能被解压」。
 * 口径错了的症状极难自查 ——
 * 旧实现按「压缩包体积 × 50」估算展开体积，
 * 一个 4 MB 的 7z 会要求 200 MB 空闲空间；空间不够时预检抛异常，
 * 而调用方对「解压失败」的处理是**把原压缩包按普通文件入库**。
 * 于是用户看到的是「7z 被塞进『其他』分类」，根本不像是一个错误。
 *
 * 把口径独立成一个文件，是为了让「预检该怎么算」这件事有唯一的、可测的地方。
 *
 * ### 三条口径
 *
 * 1. **真实展开体积**：从 7z 条目表读每个条目的声明大小（[declaredSevenZSize]）。
 *    这是唯一可信的「会占多少空间」。
 * 2. **膨胀比上限**：声明体积可以被伪造（条目头能谎报大小），
 *    所以「声明体积 / 压缩包体积」超过 [MAX_EXPANSION_RATIO] 就判为压缩炸弹。
 *    注意阈值必须**足够宽松**：真实的高压缩比内容（4 MB 重复文本压到 844 字节，
 *    接近 5000 倍）完全正常，按 50 倍去卡会把好包误杀。
 * 3. **绝对上限**：声明体积超过 [MAX_DECLARED_BYTES] 一律拒绝。
 *    膨胀比再合理，「声明 1 TB」的包也必须挡住 —— 这一条不依赖压缩包大小。
 */
internal object ArchiveSpacePrecheck {
    private const val TAG = "ArchiveSpacePrecheck"

    /**
     * 膨胀比上限（声明体积 / 压缩包体积）。
     *
     * 必须**很宽松**：真实的高压缩比内容轻松达到几千倍 ——
     * 实测 4 MB 的重复文本用 LZMA2 压成 836 字节，比例 5017 倍。
     * 这类包完全正常，按 1000 倍去卡就会把好包误杀成「压缩炸弹」。
     *
     * 这里的阈值只用来拦「明显谎报」的包，真正的兜底是 [MAX_DECLARED_BYTES]。
     */
    internal const val MAX_EXPANSION_RATIO = 100_000L

    /**
     * 单个压缩包声明展开体积的绝对上限（64 GiB）。
     *
     * 膨胀比再合理，声明到这个量级的包也一定是坏包：
     * 任何真实设备的可用空间都远小于它，而 [CabinetManager.ensureDiskSpace]
     * 会在真正写盘前用可用空间再挡一次。
     *
     * 取 64 GiB 而不是 1 TiB：1 TiB 远超任何设备，
     * 留着它等于这道防线在实践中永远不生效。
     */
    internal const val MAX_DECLARED_BYTES = 64L * 1024 * 1024 * 1024

    /**
     * 计算解压需要预留的空间。
     *
     * @param declaredTotal 条目表里声明的真实展开体积
     * @param archiveSize 压缩包本身的体积
     * @return 需要预留的字节数；null 表示「应当拒绝」（压缩炸弹）
     */
    fun requiredSpaceFor(
        declaredTotal: Long,
        archiveSize: Long,
    ): Long? {
        // 绝对上限：不依赖压缩包大小，专门拦「声明体积离谱」的包。
        if (declaredTotal > MAX_DECLARED_BYTES) return null
        // 膨胀比上限：拦「声明体积远大于压缩包」的包（条目头谎报大小）。
        if (archiveSize > 0 && declaredTotal > archiveSize * MAX_EXPANSION_RATIO) return null
        return declaredTotal
    }

    /**
     * 7z 的空间预检。
     *
     * @param probeUri 用来**另开一个流**读条目表的来源；为 null 表示读不到
     * @param archiveSize 压缩包体积
     */
    fun precheckSevenZ(
        context: Context,
        probeUri: Uri?,
        archiveSize: Long,
    ) {
        val declaredTotal = declaredSevenZSize(context, probeUri)
        if (declaredTotal == null) {
            // 条目表读不到（加密头包没密码、条目头损坏）：退回保守估算。
            precheckExpansionRatio(context, archiveSize)
            return
        }
        val required = requiredSpaceFor(declaredTotal, archiveSize)
        if (required == null) {
            PjmLogger.w(TAG, "压缩包声明展开体积异常，已拒绝: declared=$declaredTotal archive=$archiveSize")
            throw SevenZipUtils.InsufficientStorageException(context)
        }
        CabinetManager.ensureDiskSpace(context, required)
    }

    /**
     * 读 7z 条目表，累加各条目的声明大小。
     *
     * 读不到时返回 null（调用方退回保守估算），**不抛异常**：
     * 这里只是预检的一部分，拿不到精确值不等于这个包有问题。
     *
     * ### 为什么必须开**独立的流**
     *
     * `SevenZFile.close()` 会把底层 channel 一并关掉。
     * 如果这里复用解压要用的那个 channel，读完条目表后 channel 就已经关闭，
     * 后面的解压再拿同一个 channel 读就会抛 `ClosedChannelException`——
     * 表现为「7z 明明是好的却解压失败」。
     *
     * 所以这里**另开一个流**读条目表，与解压用的流完全隔离。
     * 多一次打开流的开销，换来「预检不影响解压」这个硬保证。
     */
    fun declaredSevenZSize(
        context: Context,
        probeUri: Uri?,
    ): Long? {
        if (probeUri == null) return null
        return runCatching {
            // 必须用 FileInputStream：7z 要的是 SeekableByteChannel，
            // Channels.newChannel(input) 给的是 ReadableByteChannel，不能随机定位。
            context.contentResolver.openFileDescriptor(probeUri, "r")?.use { pfd ->
                java.io.FileInputStream(pfd.fileDescriptor).use { fis ->
                    SevenZFile
                        .builder()
                        .setSeekableByteChannel(fis.channel)
                        .get()
                        .use { sevenZ ->
                            sevenZ.entries
                                .filter { !it.isDirectory && it.size > 0 }
                                .sumOf { it.size }
                        }
                }
            }
        }.getOrElse {
            PjmLogger.w(TAG, "读取 7z 条目表失败，退回保守估算", it)
            null
        }
    }

    /**
     * 读一个已落盘 7z 文件的条目表（供分卷拼接后的文件用）。
     */
    fun declaredSevenZSizeOfFile(file: File): Long? =
        runCatching {
            SevenZFile
                .builder()
                .setFile(file)
                .get()
                .use { sevenZ ->
                    sevenZ.entries
                        .filter { !it.isDirectory && it.size > 0 }
                        .sumOf { it.size }
                }
        }.getOrElse {
            PjmLogger.w(TAG, "读取 7z 条目表失败（本地文件）", it)
            null
        }

    /**
     * 拿不到真实展开体积时的保守估算：按压缩包体积乘以允许的最大膨胀比预留空间。
     *
     * 宁可早一点拒绝也不能把盘写满 —— 写满的后果是「系统级故障」（别的应用也写不进去）。
     */
    fun precheckExpansionRatio(
        context: Context,
        archiveSize: Long,
    ) {
        if (archiveSize <= 0) return
        val declaredTotal = archiveSize * MAX_EXPANSION_RATIO
        CabinetManager.ensureDiskSpace(context, declaredTotal)
    }
}
