package com.dhhxfggg.pjm.domain.util

import com.github.junrar.Archive
import net.lingala.zip4j.ZipFile
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.sevenz.SevenZMethod
import java.io.File
import java.io.InputStream

/**
 * 压缩包**只读浏览**：列目录、把单个条目解到临时文件。
 *
 * ### 为什么不复用 [SevenZipUtils.extractArchive]
 * 那个函数是「整包解压到磁盘」：浏览一个 2 GB 的压缩包只为看一眼里面有什么，
 * 却要先占 2 GB 空间，还可能在解压中途失败。浏览需要的是**按需读单个条目**。
 *
 * ### 支持的格式与各自的库
 * - zip（含加密）：zip4j —— 加密 zip 只有它能读（commons-compress 的 ZipFile 不认密码）
 * - 7z：commons-compress SevenZFile
 * - rar：junrar Archive
 *
 * 三种格式各自一套 API，这里用一个统一的 [ArchiveEntry] 收口，
 * 上层（浏览界面）不需要知道当前是哪种格式。
 *
 * ### 安全约束（与 [SevenZipUtils] 保持一致的口径）
 * - **绝不写进资源柜**：解出来的临时文件只放 cacheDir，用完即删；
 * - 单条目解出有大小上限，防压缩炸弹把存储占满；
 * - 路径不做解析/落盘，只作为压缩包内的名字展示（zip-slip 在这个场景不存在，
 *   因为从不按条目名建目录）。
 */
object ArchiveBrowser {
    private const val TAG = "ArchiveBrowser"

    /**
     * 单条目解出的最大字节数。
     *
     * 压缩炸弹的典型特征是「几 KB 解出几十 GB」：一次浏览就足以把存储写满。
     * 200 MB 覆盖正常的高清图片与长文本，同时把最坏情况限制在可清理的范围内。
     */
    private const val MAX_ENTRY_BYTES = 200L * 1024 * 1024

    /** 压缩包内的一个条目（目录或文件） */
    data class ArchiveEntry(
        /** 包内完整路径（如 `photos/a.jpg`）；界面按层级切分展示 */
        val path: String,
        val size: Long,
        val isDirectory: Boolean,
    ) {
        /** 末段名字：`photos/a.jpg` → `a.jpg` */
        val name: String get() = path.trimEnd('/').substringAfterLast('/')

        /** 所在层级（不含文件名）；根目录下的条目为空串 */
        val parentPath: String
            get() {
                val trimmed = path.trimEnd('/')
                val idx = trimmed.lastIndexOf('/')
                return if (idx < 0) "" else trimmed.substring(0, idx)
            }
    }

    /**
     * 把条目路径统一成 `/` 分隔。
     *
     * zip 规范要求用 `/`，但 Windows 上的工具（含 .NET 的 `Compress-Archive`）
     * 会把 `\` 原样写进文件名。不归一化的话整棵目录树会退化成平铺的一层，
     * 用户看到的是 `chapters\chapter1.txt` 这种串。
     *
     * 归一化只在**展示与层级切分**这一侧做；真正去压缩包里取字节时，
     * 要按归一化结果反查真实条目名（见 [findEntryPath]），不能拿归一化后的名字直接查。
     */
    private fun normalizePath(path: String): String = path.replace('\\', '/')

    /**
     * 在真实条目名里找出与 [normalized] 对应的那一项。
     *
     * 归一化后的名字可能和包里的原名不同（`\` 与 `/` 之别），所以取字节前必须反查。
     */
    private fun findEntryPath(
        realPaths: List<String>,
        normalized: String,
    ): String? {
        realPaths.firstOrNull { it == normalized }?.let { return it }
        val target = normalizePath(normalized)
        return realPaths.firstOrNull { normalizePath(it) == target }
    }

    /** 浏览结果：要么拿到条目列表，要么拿到一个可展示的失败原因 */
    sealed interface Listing {
        data class Ok(
            val entries: List<ArchiveEntry>,
            /**
             * 是否需要密码才能**读取内容**。
             *
             * 注意这不是「能不能列目录」：绝大多数加密包的文件名是明文，
             * 只有压缩数据/加密头才是密的。所以加密包同样能展开目录树，
             * 密码只在用户点开具体条目、真正要取字节时才索要。
             * 只有「连文件名都加密」的包（rar 加密头 / 7z 加密头）才列不出条目。
             */
            val encrypted: Boolean,
        ) : Listing

        /** 打不开：损坏、格式不支持、需要密码等。message 直接给用户看 */
        data class Failed(
            val message: String,
        ) : Listing
    }

    /**
     * 列出压缩包内的全部条目。
     *
     * **必须在 IO 线程调用**：三种格式都要读中央目录/文件尾，属于磁盘 IO。
     *
     * @param password 加密包密码；null 表示没提供。加密包不给密码时列不出目录，
     *   返回 [Listing.Failed] 由界面提示输入密码
     */
    fun list(
        file: File,
        password: String? = null,
    ): Listing {
        if (!file.exists() || !file.isFile) return Listing.Failed(REASON_FILE_MISSING)
        // 真实格式看魔数（改名/错后缀也认得出），认不出才退回扩展名。
        val format = ArchiveFormatSniffer.sniffOrNull(file) ?: return Listing.Failed(REASON_UNSUPPORTED)
        return try {
            when (format) {
                SevenZipUtils.ArchiveFormat.ZIP -> listZip(file, password)
                SevenZipUtils.ArchiveFormat.SEVEN_Z -> list7z(file, password)
                SevenZipUtils.ArchiveFormat.RAR -> listRar(file, password)
                SevenZipUtils.ArchiveFormat.TAR, SevenZipUtils.ArchiveFormat.TAR_GZ,
                SevenZipUtils.ArchiveFormat.TAR_BZ2, SevenZipUtils.ArchiveFormat.TAR_XZ,
                ->
                    Listing.Ok(TarLikeArchiveExtractor.listEntries(file, format), encrypted = false)
            }
        } catch (e: Exception) {
            if (e is java.util.zip.ZipException || e.message?.contains("encrypt", ignoreCase = true) == true) {
                Listing.Failed(REASON_NEED_PASSWORD)
            } else {
                PjmLogger.w(TAG, "列出压缩包失败: ${file.name} / ${e.javaClass.simpleName}: ${e.message}")
                Listing.Failed(e.message?.takeIf { it.isNotBlank() } ?: REASON_CORRUPT)
            }
        }
    }

    private fun listZip(
        file: File,
        password: String?,
    ): Listing {
        // **不能用 isEncrypted 提前拦截。**
        //
        // isEncrypted 只反映「加密头」（连文件名都加密），而绝大多数加密 zip
        // 只加密数据、文件名是明文。按 isEncrypted 判定会把这类包直接拒绝列目录，
        // 用户连里面有几个文件都看不到 —— 文件管理器不该是这个行为。
        //
        // 能不能列目录由「读中央目录是否抛异常」决定；
        // 是否加密记在 encrypted 上，密码推迟到真正取字节时才向用户要。
        val zip = if (password != null) ZipFile(file, password.toCharArray()) else ZipFile(file)
        val headers =
            try {
                zip.getFileHeaders()
            } catch (e: Exception) {
                // 连中央目录都读不出来：几乎都是「加密头 + 没密码」
                if (isPasswordFailure(e)) return Listing.Failed(REASON_NEED_PASSWORD)
                throw e
            }
        val entries =
            headers.map { h ->
                ArchiveEntry(
                    path = normalizePath(h.fileName),
                    size = h.uncompressedSize.coerceAtLeast(0L),
                    // zip4j 的 fileName 以 / 结尾表示目录；isDirectory 也可用，两者取并集更稳
                    isDirectory = h.isDirectory || h.fileName.endsWith("/") || h.fileName.endsWith("\\"),
                )
            }
        // 文件加密 = 有任一非目录条目 isEncrypted。
        // 目录条目不算：它们本来就没有需要解密的内容。
        val anyEncrypted = headers.any { !it.isDirectory && it.isEncrypted }
        return Listing.Ok(entries, encrypted = anyEncrypted)
    }

    private fun list7z(
        file: File,
        password: String?,
    ): Listing {
        val builder = SevenZFile.builder().setFile(file)
        if (!password.isNullOrEmpty()) builder.setPassword(password)
        val sevenZ =
            try {
                builder.get()
            } catch (e: Exception) {
                // 7z 的加密头：不提供密码连条目表都读不出来
                if (isPasswordFailure(e)) return Listing.Failed(REASON_NEED_PASSWORD)
                throw e
            }
        return sevenZ.use { archive ->
            val entries = mutableListOf<ArchiveEntry>()
            var anyEncrypted = false
            // 必须按 nextEntry 顺序枚举：commons-compress 1.28 的 getEntries() 返回副本，
            // 其 contentMethods 只有在 nextEntry 到达该条目后才会被填充（见 SevenZFile#getNextEntry），
            // 用 entries 判断加密会把内容加密、文件名未加密的 7z 误标成明文。
            var e = archive.nextEntry
            while (e != null) {
                val path = normalizePath(e.name ?: "")
                if (path.isNotEmpty()) {
                    entries.add(
                        ArchiveEntry(
                            path = path,
                            size = e.size.coerceAtLeast(0L),
                            isDirectory = e.isDirectory,
                        ),
                    )
                }
                if (!e.isDirectory && isEntryEncrypted(e)) anyEncrypted = true
                e = archive.nextEntry
            }
            Listing.Ok(entries, encrypted = anyEncrypted)
        }
    }

    private fun listRar(
        file: File,
        password: String?,
    ): Listing {
        val archive = if (password != null) Archive(file, password) else Archive(file)
        return archive.use { a ->
            val headers =
                try {
                    a.fileHeaders ?: emptyList()
                } catch (e: Exception) {
                    if (isPasswordFailure(e)) return Listing.Failed(REASON_NEED_PASSWORD)
                    throw e
                }
            val entries =
                headers.mapNotNull { h ->
                    // junrar 8.x 用 getFileName()；7.x 的 getFileNameString() 已被移除
                    val name = h.fileName ?: return@mapNotNull null
                    ArchiveEntry(
                        path = normalizePath(name),
                        size = h.fullUnpackSize.coerceAtLeast(0L),
                        isDirectory = h.isDirectory,
                    )
                }
            // RAR 的加密有两种：加密头（连名字都密）与只加密文件内容。
            // 后者文件名是明文，能正常列目录，密码等到取字节时再要。
            val anyEncrypted = headers.any { !it.isDirectory && it.isEncrypted }
            Listing.Ok(entries, encrypted = anyEncrypted)
        }
    }

    /**
     * 判断异常是否属于「需要密码」。
     *
     * 三个库的措辞各不相同（zip4j 抛 ZipException("... encrypted ...")、
     * 7z 抛 PasswordRequiredException、junrar 抛 RarException("password")），
     * 所以按关键字匹配，且**必须大小写不敏感** —— 否则 "Password" 首字母大写时漏判，
     * 用户会看到一个「压缩包已损坏」的提示，然后去删掉一个其实完好的包。
     */
    private fun isPasswordFailure(e: Throwable): Boolean = ArchiveRarExtractor.isPasswordFailure(e)

    /** 7z 条目是否被 AES256SHA256 加密（contentMethods 需在 nextEntry 之后读取） */
    private fun isEntryEncrypted(entry: org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry): Boolean = entry.contentMethods?.any { it.method == SevenZMethod.AES256SHA256 } == true

    /**
     * 取 [currentDir] 这一层的**直接子项**，目录在前、文件在后，各自按名字排序。
     *
     * 压缩包里的路径是扁平的，而且很多 zip 根本不写目录条目：`a/b/c.txt` 可能只有
     * 这一条记录，`a/` 和 `a/b/` 都不存在。所以这里做两件事：
     * 1. 剩余部分不含 `/` 的条目就是本层文件，直接列出；
     * 2. 剩余部分含 `/` 的条目，取首段名归并成一个**合成目录**（去重）。
     *    这样即使包里没有目录条目，层级也能正常展开。
     *
     * @param currentDir 包内当前路径（根目录为空串）
     */
    fun childEntries(
        entries: List<ArchiveEntry>,
        currentDir: String,
    ): List<ArchiveEntry> {
        val prefix = if (currentDir.isEmpty()) "" else currentDir.trimEnd('/') + "/"
        val direct = ArrayList<ArchiveEntry>()
        val syntheticDirs = LinkedHashMap<String, Unit>()

        entries.forEach { entry ->
            if (!entry.path.startsWith(prefix)) return@forEach
            val relative = entry.path.removePrefix(prefix).trimEnd('/')
            if (relative.isEmpty()) return@forEach
            val slash = relative.indexOf('/')
            if (slash < 0) {
                direct += entry
            } else {
                syntheticDirs.putIfAbsent(relative.substring(0, slash), Unit)
            }
        }

        // 真实目录条目与合成目录合并去重：同一个目录可能既被显式写出、又由深层路径推导出来
        val dirs = LinkedHashMap<String, ArchiveEntry>()
        syntheticDirs.keys.forEach { name -> dirs[name] = syntheticDir(prefix, name) }
        direct
            .filter { it.isDirectory }
            .forEach { entry ->
                val name = entry.path.removePrefix(prefix).trimEnd('/')
                if (name.isNotEmpty() && !name.contains('/')) dirs[name] = entry
            }

        val files = direct.filter { !it.isDirectory }
        return dirs.values.sortedBy { it.name.lowercase() } + files.sortedBy { it.name.lowercase() }
    }

    private fun syntheticDir(
        prefix: String,
        name: String,
    ): ArchiveEntry = ArchiveEntry(path = prefix + name + "/", size = 0L, isDirectory = true)

    /**
     * 解出单个条目，**先试密码本里已保存的密码**。
     *
     * 用户成功解开过一次加密包后，不该为同一个包的第二次浏览再输一遍密码。
     * 顺序：显式密码 → 已保存密码（最近用过的在前）→ 都没有则报告需要密码。
     *
     * 命中已保存密码时会通过 [onPasswordHit] 上报，让调用方把该密码挪到队首
     * （下次更快命中）并告诉用户「用的是保存的密码」—— 否则用户会以为这个包本来就没密码。
     *
     * @return 解出结果；同时把实际成功的密码通过 [onPasswordHit] 回传
     */
    fun extractEntryWithSavedPassword(
        archive: File,
        entryPath: String,
        target: File,
        explicitPassword: String?,
        savedPasswords: List<String>,
        onPasswordHit: (String) -> Unit = {},
    ): ExtractResult {
        if (!explicitPassword.isNullOrEmpty()) {
            val result = extractEntry(archive, entryPath, target, explicitPassword)
            if (result == ExtractResult.Ok) onPasswordHit(explicitPassword)
            return result
        }
        // **先试一次不带密码**。
        //
        // 这一步不能省：未加密的包直接就能解出来；若先拿密码本里的密码去试，
        // 会用错密码去开一个根本不需要密码的文件。密码本为空时更不能直接返回
        // Failed —— 那会把「没密码的包」报成「解不出这个文件：可能已损坏」。
        val plain = extractEntry(archive, entryPath, target, null)
        if (plain != ExtractResult.NeedPassword) return plain

        savedPasswords.forEach { candidate ->
            val result = extractEntry(archive, entryPath, target, candidate)
            if (result == ExtractResult.Ok) {
                onPasswordHit(candidate)
                return result
            }
            // 只有「需要密码」才继续试下一个；条目本身不存在/损坏时试更多密码没有意义
            if (result == ExtractResult.Failed) return result
        }
        return ExtractResult.NeedPassword
    }

    sealed interface ExtractResult {
        data object Ok : ExtractResult

        /** 密码缺失或错误：界面应提示用户输入/重输，而不是报「文件坏了」 */
        data object NeedPassword : ExtractResult

        /** 条目不存在、超出大小上限、压缩包损坏等 */
        data object Failed : ExtractResult
    }

    /**
     * 把单个条目解到 [target] 文件。
     *
     * 返回 [ExtractResult.NeedPassword] 时调用方应让用户输密码后重试 ——
     * 这与「条目损坏」必须区分开：混在一起会让用户对完好的文件失去信心。
     */
    fun extractEntry(
        archive: File,
        entryPath: String,
        target: File,
        password: String? = null,
    ): ExtractResult {
        if (!archive.exists()) return ExtractResult.Failed
        return try {
            val format = ArchiveFormatSniffer.sniffOrNull(archive)
            val ok =
                when (format) {
                    SevenZipUtils.ArchiveFormat.ZIP -> extractZipEntry(archive, entryPath, target, password)
                    SevenZipUtils.ArchiveFormat.SEVEN_Z -> extract7zEntry(archive, entryPath, target, password)
                    SevenZipUtils.ArchiveFormat.RAR -> extractRarEntry(archive, entryPath, target, password)
                    null -> false
                    SevenZipUtils.ArchiveFormat.TAR,
                    SevenZipUtils.ArchiveFormat.TAR_GZ,
                    SevenZipUtils.ArchiveFormat.TAR_BZ2,
                    SevenZipUtils.ArchiveFormat.TAR_XZ,
                    -> extractTarLikeEntry(archive, format, entryPath, target)
                }
            if (!ok) {
                target.delete()
                PjmLogger.w(TAG, "解出条目失败或超出上限: $entryPath")
                ExtractResult.Failed
            } else {
                ExtractResult.Ok
            }
        } catch (e: Exception) {
            target.delete()
            PjmLogger.w(TAG, "解出条目异常: $entryPath / ${e.javaClass.simpleName}: ${e.message}")
            if (isPasswordFailure(e)) ExtractResult.NeedPassword else ExtractResult.Failed
        }
    }

    private fun extractZipEntry(
        archive: File,
        entryPath: String,
        target: File,
        password: String?,
    ): Boolean {
        val zip = if (password != null) ZipFile(archive, password.toCharArray()) else ZipFile(archive)
        // 列表侧把 `\` 归一化成了 `/`，所以这里不能直接拿 entryPath 查，必须反查真实名
        val realPath = findEntryPath(zip.getFileHeaders().map { it.fileName }, entryPath) ?: return false
        val header = zip.getFileHeader(realPath) ?: return false
        if (header.uncompressedSize > MAX_ENTRY_BYTES) return false
        zip.getInputStream(header).use { input -> return copyBounded(input, target) }
    }

    private fun extract7zEntry(
        archive: File,
        entryPath: String,
        target: File,
        password: String?,
    ): Boolean {
        val builder = SevenZFile.builder().setFile(archive)
        if (!password.isNullOrEmpty()) builder.setPassword(password)
        builder.get().use { sevenZ ->
            var entry = sevenZ.nextEntry
            while (entry != null) {
                // 同上：按归一化后的名字比对，避免 `\` 与 `/` 的差异导致找不到条目
                val matches = !entry.isDirectory && normalizePath(entry.name ?: "") == entryPath
                if (matches) {
                    if (entry.size > MAX_ENTRY_BYTES) return false
                    target.outputStream().use { out ->
                        // SevenZFile 不是 InputStream，只能自己读再写
                        var total = 0L
                        val buffer = ByteArray(BUFFER_SIZE)
                        while (true) {
                            val n = sevenZ.read(buffer)
                            if (n < 0) break
                            total += n
                            if (total > MAX_ENTRY_BYTES) return false
                            out.write(buffer, 0, n)
                        }
                    }
                    return true
                }
                entry = sevenZ.nextEntry
            }
        }
        return false
    }

    private fun extractRarEntry(
        archive: File,
        entryPath: String,
        target: File,
        password: String?,
    ): Boolean = ArchiveRarExtractor.extract(archive, entryPath, target, password, MAX_ENTRY_BYTES, ::findEntryPath)

    private fun extractTarLikeEntry(
        archive: File,
        format: SevenZipUtils.ArchiveFormat,
        entryPath: String,
        target: File,
    ): Boolean = TarLikeArchiveExtractor.extractToFile(archive, format, entryPath, target, MAX_ENTRY_BYTES)

    /** 把 [input] 复制到 [target]，超过上限立即中止。正常读完返回 true */
    private fun copyBounded(
        input: InputStream,
        target: File,
    ): Boolean {
        var total = 0L
        val buffer = ByteArray(BUFFER_SIZE)
        target.outputStream().use { out ->
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                total += n
                if (total > MAX_ENTRY_BYTES) return false
                out.write(buffer, 0, n)
            }
        }
        return true
    }

    private const val BUFFER_SIZE = 64 * 1024

    internal const val REASON_FILE_MISSING = "文件不存在"
    internal const val REASON_UNSUPPORTED = "不支持的压缩格式"
    internal const val REASON_NEED_PASSWORD = "需要密码"
    internal const val REASON_CORRUPT = "压缩包已损坏或格式不受支持"
}
