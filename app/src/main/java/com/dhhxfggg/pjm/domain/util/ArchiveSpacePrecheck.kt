package com.dhhxfggg.pjm.domain.util

import android.content.Context
import android.net.Uri
import org.apache.commons.compress.PasswordRequiredException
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
 *
 * ### 拿不到条目表时**不许**用膨胀比上限去撑空间
 *
 * 读条目表失败只剩两种可能：
 *  - **头部加密**（条目表本身被加密，没有密码读不出来）；
 *  - 条目头损坏。
 *
 * 第一种是绝大多数：7z 的「加密文件名」模式下整个头部都被加密，
 * 没有密码时连「里面有什么」都读不到。此时**唯一正确的动作是问密码**，
 * 而不是「按最坏情况预留空间」。
 *
 * 曾经在这里退回「压缩包体积 × [MAX_EXPANSION_RATIO]」的保守估算，
 * 而 [MAX_EXPANSION_RATIO] 是为「拦截谎报体积」设的上限（十万倍），
 * 拿它当「预计展开体积」用，等于要求 4 MB 的包预留 400 GB 空间 ——
 * 手机上永远是「空间不足」，于是预检抛空间异常，
 * 而这个异常发生在**密码框之前**：用户根本没机会输密码，
 * 加密包被当成普通文件入库。症状与最初要修的 bug 一模一样。
 *
 * 所以读不到条目表时**只做一件事**：把「需要密码」这件事如实报出去。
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
     * 预检读不到条目表时的结论。
     *
     * 必须区分三件事，混在一起就会让用户反复弹密码框或者误判成坏包：
     *  - [Probe.NeedsPassword]：条目表被加密（或被密码保护），**问密码**是对的；
     *  - [Probe.Unreadable]：条目头真的坏了，**当坏包**是对的；
     *  - [Probe.Declared]：读到了，按声明体积算空间。
     *
     * ### 为什么「密码错误」也算 NeedsPassword
     *
     * 头部加密的 7z，**错误密码**读条目表抛的是
     * `IOException("Checksum verification failed.")` —— 与「条目头损坏」同形。
     * 但从调用方的视角，这两者的下一步动作**完全一样**：
     * 都该让用户再输一次密码（密码错了要重来，包坏了也要重来）。
     * 把它判成「包坏了」会让用户看着一个完好无损的包反复失败；
     * 把它判成「包没坏」也不对 —— 那只是同样的输入换个说法。
     */
    sealed interface Probe {
        /** 读到了条目表：值是各条目声明大小之和 */
        data class Declared(
            val total: Long,
        ) : Probe

        /** 头部加密（或密码不对）：需要问密码 */
        data object NeedsPassword : Probe

        /** 条目头真的坏了：这个包解不开 */
        data object Unreadable : Probe
    }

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
     * @param password 已知密码（可能有）。带上它才能读**头部加密**包的条目表；
     *   不带时头部加密包读不到条目表，只能如实报「需要密码」。
     */
    fun precheckSevenZ(
        context: Context,
        probeUri: Uri?,
        archiveSize: Long,
        password: CharArray? = null,
    ) {
        when (val probe = probeSevenZ(context, probeUri, password)) {
            is Probe.Declared -> enforceDeclaredSpace(context, probe.total, archiveSize)
            // 头部加密：唯一正确的动作是问密码。
            // 抛空间异常会让用户永远看不到密码框 —— 那正是这个缺陷最初的症状。
            Probe.NeedsPassword -> throw SevenZipUtils.EncryptedArchiveException(PRECHECK_NEEDS_PASSWORD)
            // 条目头坏了：这是「这个包解不开」，让调用方按普通文件入库并报错，
            // 不要假装成「需要密码」（用户会以为包是好的，只是没输对密码）。
            Probe.Unreadable -> throw SevenZipUtils.NotAnArchiveException("7z 条目头无法解析")
        }
    }

    /**
     * 对**已经打开**的 SevenZFile 做空间预检，供解压通道复用同一个实例。
     *
     * 以前 7z 通道先打开一次读条目表做预检，close 后再打开一次真正解压：
     * 头部加密或条目表很大的 7z 等于被完整解析两遍，白白多耗时间与内存。
     * 现在由解压通道打开一次，预检与解压共用它（`getEntries()` 是只读快照，不移动迭代游标）。
     */
    fun precheckSevenZFile(
        context: Context,
        sevenZ: SevenZFile,
        archiveSize: Long,
    ) {
        val declared =
            try {
                sevenZ.entries.filter { !it.isDirectory && it.size > 0 }.sumOf { it.size }
            } catch (e: Exception) {
                if (e is PasswordRequiredException || isHeaderChecksumFailure(e)) {
                    PjmLogger.i(TAG, "7z 条目表需要密码（预检复用）")
                    throw SevenZipUtils.EncryptedArchiveException(PRECHECK_NEEDS_PASSWORD)
                }
                PjmLogger.w(TAG, "读取 7z 条目表失败", e)
                throw SevenZipUtils.NotAnArchiveException("7z 条目头无法解析")
            }
        enforceDeclaredSpace(context, declared, archiveSize)
    }

    /**
     * 打开 7z 并返回可用的 [SevenZFile]：把打开阶段的异常翻译成调用方能识别的语义。
     *
     * 头部加密的 7z 在 `builder.get()` 阶段就读不到条目表（PasswordRequiredException），
     * 若不在这里翻译，异常会逃到外层的通用分类逻辑里被误判成「解压失败」按普通文件入库，
     * 而不是回到密码框。密码错误导致的头部校验和失败与「头部损坏」同形，下一步动作也相同：
     * 让用户重新输入密码。
     */
    fun openSevenZ(
        channel: java.nio.channels.SeekableByteChannel,
        password: CharArray?,
    ): SevenZFile =
        try {
            val builder = SevenZFile.builder().setSeekableByteChannel(channel)
            password?.let { builder.setPassword(it) }
            builder.get()
        } catch (e: PasswordRequiredException) {
            PjmLogger.i(TAG, "7z 头部加密，需要密码才能读取条目表")
            throw SevenZipUtils.EncryptedArchiveException(PRECHECK_NEEDS_PASSWORD)
        } catch (e: Exception) {
            if (isHeaderChecksumFailure(e) || isWrongPasswordHeaderFailure(password, e)) {
                PjmLogger.i(TAG, "7z 条目表解密失败（密码不对或条目头损坏）: " + e.javaClass.simpleName)
                throw SevenZipUtils.EncryptedArchiveException(PRECHECK_NEEDS_PASSWORD)
            }
            PjmLogger.i(TAG, "读取 7z 条目表失败: " + e.javaClass.simpleName)
            throw SevenZipUtils.NotAnArchiveException("7z 条目头无法解析")
        }

    private fun enforceDeclaredSpace(
        context: Context,
        declaredTotal: Long,
        archiveSize: Long,
    ) {
        val required = requiredSpaceFor(declaredTotal, archiveSize)
        if (required == null) {
            PjmLogger.w(TAG, "压缩包声明展开体积异常，已拒绝: declared=" + declaredTotal + " archive=" + archiveSize)
            throw SevenZipUtils.InsufficientStorageException(context)
        }
        CabinetManager.ensureDiskSpace(context, required)
    }

    /**
     * 读 7z 条目表并给出结论。
     *
     * @param password 已知密码；头部加密的包必须带上它才读得到条目表
     */
    fun probeSevenZ(
        context: Context,
        probeUri: Uri?,
        password: CharArray? = null,
    ): Probe {
        if (probeUri == null) return Probe.Unreadable
        return try {
            // 必须用 FileInputStream：7z 要的是 SeekableByteChannel，
            // Channels.newChannel(input) 给的是 ReadableByteChannel，不能随机定位。
            context.contentResolver.openFileDescriptor(probeUri, "r")?.use { pfd ->
                java.io.FileInputStream(pfd.fileDescriptor).use { fis ->
                    val builder = SevenZFile.builder().setSeekableByteChannel(fis.channel)
                    password?.let { builder.setPassword(it) }
                    builder
                        .get()
                        .use { sevenZ ->
                            Probe.Declared(
                                sevenZ.entries
                                    .filter { !it.isDirectory && it.size > 0 }
                                    .sumOf { it.size },
                            )
                        }
                }
            } ?: Probe.Unreadable
        } catch (e: PasswordRequiredException) {
            // 头部加密：没密码读不出条目表 —— 这是「需要密码」，不是空间问题。
            PjmLogger.i(TAG, "7z 头部加密，需要密码才能读取条目表")
            Probe.NeedsPassword
        } catch (e: Exception) {
            if (isHeaderChecksumFailure(e)) {
                // 头部加密 + 密码错误：条目表的解密校验和对不上。
                // 与「条目头损坏」同形，但下一步动作相同（再问一次密码）。
                PjmLogger.i(TAG, "7z 条目表校验失败（可能是密码不对）")
                Probe.NeedsPassword
            } else {
                PjmLogger.i(TAG, "读取 7z 条目表失败: " + e.javaClass.simpleName)
                Probe.Unreadable
            }
        }
    }

    /**
     * 条目表校验和失败。
     *
     * 头部加密的 7z 读条目表时，解密出来的头部要过 CRC；
     * 密码不对时这个 CRC 必然对不上，commons-compress 抛
     * `IOException("Checksum verification failed.")`。
     *
     * 注意它与「条目头真的损坏」无法从异常形态区分 ——
     * 但两者的下一步动作相同（让用户重来），所以按「需要密码」处理。
     */
    internal fun isHeaderChecksumFailure(e: Throwable): Boolean {
        val text = (e.javaClass.simpleName + " " + (e.message ?: "")).lowercase()
        return text.contains("checksum verification failed") ||
            text.contains("nextheader crc-32 mismatch")
    }

    /**
     * 提供了非空密码后，打开 7z 头部抛出的异常是否属于「密码错误导致解不开头部」。
     *
     * 7zAES 不校验密码本身：错误密码解出的字节喂给头部压缩流（LZMA1/LZMA2），
     * 抛出的形态取决于编码器参数：既可能是校验和失败，也可能是 CorruptedInputException
     * 或解出非 kHeader 魔数后的 Broken or unsupported archive。
     */
    internal fun isWrongPasswordHeaderFailure(
        password: CharArray?,
        e: Throwable,
    ): Boolean {
        if (password == null || password.isEmpty()) return false
        if (isHeaderChecksumFailure(e)) return true
        val text = (e.javaClass.simpleName + " " + (e.message ?: "")).lowercase()
        return e is org.tukaani.xz.CorruptedInputException ||
            text.contains("broken or unsupported archive: no header") ||
            text.contains("range coder") ||
            text.contains("corrupted data")
    }

    /**
     * 读一个已落盘 7z 文件的条目表（供分卷拼接后的文件用）。
     */
    fun declaredSevenZSizeOfFile(
        file: File,
        password: CharArray? = null,
    ): Long? =
        when (val probe = probeSevenZFile(file, password)) {
            is Probe.Declared -> probe.total
            Probe.NeedsPassword -> null
            Probe.Unreadable -> null
        }

    /** 读一个已落盘 7z 文件的条目表并给出结论。 */
    fun probeSevenZFile(
        file: File,
        password: CharArray? = null,
    ): Probe =
        try {
            val builder = SevenZFile.builder().setFile(file)
            password?.let { builder.setPassword(it) }
            builder
                .get()
                .use { sevenZ ->
                    Probe.Declared(
                        sevenZ.entries
                            .filter { !it.isDirectory && it.size > 0 }
                            .sumOf { it.size },
                    )
                }
        } catch (e: PasswordRequiredException) {
            PjmLogger.i(TAG, "7z 头部加密，需要密码才能读取条目表（本地文件）")
            Probe.NeedsPassword
        } catch (e: Exception) {
            if (isHeaderChecksumFailure(e)) {
                PjmLogger.i(TAG, "7z 条目表校验失败（可能是密码不对）（本地文件）")
                Probe.NeedsPassword
            } else {
                PjmLogger.i(TAG, "读取 7z 条目表失败（本地文件）: " + e.javaClass.simpleName)
                Probe.Unreadable
            }
        }

    /**
     * 按**已知**的声明展开体积做空间预检。
     *
     * @param declaredTotal 声明展开体积；null 或 0 表示拿不到，跳过预检
     *
     * 拿不到就跳过，而不是按上限撑空间：撑空间会把「本来能解开的包」
     * 变成「空间不足」——真实设备上等于全部失败。
     * 真正写盘时还有 [CabinetManager.digestFileToEntity] 那道按实际大小的检查兜底。
     */
    fun precheckDeclared(
        context: Context,
        declaredTotal: Long?,
    ) {
        if (declaredTotal == null || declaredTotal <= 0L) return
        if (declaredTotal > MAX_DECLARED_BYTES) {
            PjmLogger.w(TAG, "压缩包声明展开体积异常，已拒绝: declared=" + declaredTotal)
            throw SevenZipUtils.InsufficientStorageException(context)
        }
        CabinetManager.ensureDiskSpace(context, declaredTotal)
    }

    /**
     * RAR 的声明展开体积：文件头里直接写着每个条目的原始大小。
     *
     * 读不到（加密头的 RAR、文件头损坏）时返回 null，交给调用方跳过预检。
     */
    fun declaredRarSize(file: File): Long? =
        runCatching {
            com.github.junrar.Archive(file).use { archive ->
                archive.fileHeaders
                    .filter { !it.isDirectory }
                    .sumOf { it.fullUnpackSize }
            }
        }.getOrElse { e ->
            PjmLogger.w(TAG, "读取 RAR 文件头失败，跳过空间预检", e)
            null
        }

    /**
     * 预检时用来报告「这个包需要密码」的文件名占位。
     *
     * 真实文件名由调用方在收到 [SevenZipUtils.EncryptedArchiveException] 后补上，
     * 这里只需要一个非空标记让异常能构造出来。
     */
    internal const val PRECHECK_NEEDS_PASSWORD = "(需要密码)"
}
