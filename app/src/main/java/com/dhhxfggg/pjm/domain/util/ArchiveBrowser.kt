package com.dhhxfggg.pjm.domain.util

import com.github.junrar.Archive
import net.lingala.zip4j.ZipFile
import org.apache.commons.compress.archivers.sevenz.SevenZFile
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
     * 用户看到的是 `chapters\chapter1.txt` 这种串 —— 实测就是这样。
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
            /** 是否加密（加密包在没有密码时列不出条目名） */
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
        val ext = file.extension.lowercase()
        return try {
            when (ext) {
                "zip" -> listZip(file, password)
                "7z" -> list7z(file, password)
                "rar" -> listRar(file, password)
                else -> Listing.Failed(REASON_UNSUPPORTED)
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
        val zip = if (password != null) ZipFile(file, password.toCharArray()) else ZipFile(file)
        val encrypted = runCatching { zip.isEncrypted }.getOrDefault(false)
        // 加密包没给密码：getFileHeaders 会抛异常，这里提前给出可读原因
        if (encrypted && password.isNullOrEmpty()) return Listing.Failed(REASON_NEED_PASSWORD)
        val entries =
            zip.getFileHeaders().map { h ->
                ArchiveEntry(
                    path = normalizePath(h.fileName),
                    size = h.uncompressedSize.coerceAtLeast(0L),
                    // zip4j 的 fileName 以 / 结尾表示目录；isDirectory 也可用，两者取并集更稳
                    isDirectory = h.isDirectory || h.fileName.endsWith("/") || h.fileName.endsWith("\\"),
                )
            }
        return Listing.Ok(entries, encrypted)
    }

    private fun list7z(
        file: File,
        password: String?,
    ): Listing {
        val builder = SevenZFile.builder().setFile(file)
        if (!password.isNullOrEmpty()) builder.setPassword(password)
        val sevenZ = builder.get()
        return sevenZ.use { archive ->
            val entries =
                archive.entries
                    .map { e ->
                        ArchiveEntry(
                            path = normalizePath(e.name ?: ""),
                            size = e.size.coerceAtLeast(0L),
                            isDirectory = e.isDirectory,
                        )
                    }.filter { it.path.isNotEmpty() }
            Listing.Ok(entries, encrypted = entries.isEmpty() && password.isNullOrEmpty())
        }
    }

    private fun listRar(
        file: File,
        password: String?,
    ): Listing {
        val archive = if (password != null) Archive(file, password) else Archive(file)
        return archive.use { a ->
            val headers = a.fileHeaders ?: emptyList()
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
            Listing.Ok(entries, encrypted = false)
        }
    }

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
     * 把单个条目解到 [target] 文件。
     *
     * @return 成功为 true；失败或超过 [MAX_ENTRY_BYTES] 为 false（并清理半截文件）
     */
    fun extractEntry(
        archive: File,
        entryPath: String,
        target: File,
        password: String? = null,
    ): Boolean {
        if (!archive.exists()) return false
        return try {
            val ok =
                when (archive.extension.lowercase()) {
                    "zip" -> extractZipEntry(archive, entryPath, target, password)
                    "7z" -> extract7zEntry(archive, entryPath, target, password)
                    "rar" -> extractRarEntry(archive, entryPath, target, password)
                    else -> false
                }
            if (!ok) {
                target.delete()
                PjmLogger.w(TAG, "解出条目失败或超出上限: $entryPath")
            }
            ok
        } catch (e: Exception) {
            target.delete()
            PjmLogger.w(TAG, "解出条目异常: $entryPath / ${e.javaClass.simpleName}: ${e.message}")
            false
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
    ): Boolean {
        val rar = if (password != null) Archive(archive, password) else Archive(archive)
        rar.use { a ->
            // junrar 8.x：先按 getFileName() 找到 header，再用 getInputStream 读
            val headers = a.fileHeaders ?: return false
            val realPath =
                findEntryPath(headers.mapNotNull { it.fileName }, entryPath) ?: return false
            val header = headers.firstOrNull { it.fileName == realPath } ?: return false
            if (header.fullUnpackSize > MAX_ENTRY_BYTES) return false
            a.getInputStream(header).use { input -> return copyBounded(input, target) }
        }
    }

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
