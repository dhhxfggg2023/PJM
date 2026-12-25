package com.dhhxfggg.pjm.domain.util

import com.github.junrar.Archive
import java.io.File

/**
 * 压缩包浏览的 RAR 通道与密码失败判定（从 [ArchiveBrowser] 拆出）。
 *
 * ### 为什么 RAR 单条目预览不再走 getInputStream
 * junrar 的 getInputStream 把解压丢到后台线程、经管道回传，密码错/CRC 错的异常要等读到管道末尾
 * 才以 IOException 形式出现；而 [Archive.extractFile] 在当前线程同步解压，异常直接抛出，
 * 能在这一层区分「需要密码」与「已损坏」，也不会留下半截内容。
 */
internal object ArchiveRarExtractor {
    /**
     * 解出单个条目到 [target]。
     *
     * @param findRealPath 把归一化后的包内路径反查成包内真实条目名（见 ArchiveBrowser.findEntryPath）
     * @return 成功 true；找不到条目、超大小上限或解压失败抛异常（由调用方分类）
     */
    fun extract(
        archive: File,
        entryPath: String,
        target: File,
        password: String?,
        maxEntryBytes: Long,
        entryOrdinal: Int = -1,
        findRealPath: (List<String>, String) -> String?,
    ): Boolean {
        val rar = if (password != null) Archive(archive, password) else Archive(archive)
        rar.use { a ->
            val headers = a.fileHeaders ?: return false
            val targetPath = entryPath.replace('\\', '/')
            val byOrdinal = headers.getOrNull(entryOrdinal)?.takeIf { h -> h.fileName?.replace('\\', '/') == targetPath }
            val header =
                byOrdinal
                    ?: findRealPath(headers.mapNotNull { it.fileName }, entryPath)?.let { realPath ->
                        headers.firstOrNull { it.fileName == realPath }
                    }
                    ?: return false
            if (header.fullUnpackSize > maxEntryBytes) return false
            // 先解到临时文件再改名：失败时不会留下半截的正式目标。
            val temp = File(target.parentFile ?: return false, target.name + ".part_" + System.nanoTime())
            try {
                temp.outputStream().use { out -> a.extractFile(header, out) }
                if (target.exists()) target.delete()
                if (!temp.renameTo(target)) {
                    temp.copyTo(target, overwrite = true)
                    temp.delete()
                }
                return true
            } catch (e: Exception) {
                // 加密条目解不开（CRC 错/乱码/解密器失败）在 RAR 里最常见的原因就是密码错；
                // 未加密条目损坏则继续按 Failed 处理，不误导用户输密码。
                if (header.isEncrypted) throw SevenZipUtils.EncryptedArchiveException(archive.name) else throw e
            } finally {
                if (temp.exists()) temp.delete()
            }
        }
    }

    /**
     * 判断异常是否属于「需要密码」。
     *
     * 三个库的措辞各不相同（zip4j 抛 ZipException("... encrypted ...")、7z 抛 PasswordRequiredException、
     * junrar 抛 RarException("password")），所以按关键字匹配且大小写不敏感。
     * junrar 8.x 会把真实异常挂在 IOException("Extraction failed", cause) 的 cause 上，
     * 必须沿 cause 链查找，否则「密码不对」会被误报成「已损坏」。
     */
    fun isPasswordFailure(e: Throwable): Boolean {
        var current: Throwable? = e
        var depth = 0
        while (current != null && depth < 6) {
            val name = current.javaClass.simpleName
            // 注意不含 CorruptHeaderException：未加密的损坏 RAR 头也会抛它，不能误判成需要密码
            if (name == "WrongPasswordException" ||
                name == "InitDeciphererFailedException" ||
                name == "UnsupportedRarEncryptedException"
            ) {
                return true
            }
            val text = (current.javaClass.simpleName + " " + (current.message ?: "")).lowercase()
            if (text.contains("password") ||
                text.contains("encrypt") ||
                text.contains("decrypt") ||
                text.contains("aes")
            ) {
                return true
            }
            if (current.cause === current) break
            current = current.cause
            depth++
        }
        return false
    }
}
