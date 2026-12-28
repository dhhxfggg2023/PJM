package com.dhhxfggg.pjm.domain.util

import android.content.Context
import android.os.Build
import com.dhhxfggg.pjm.data.model.FileEntity
import java.io.File
import java.nio.file.Files
import java.util.UUID

/**
 * 规范命名的分享副本：硬链接优先、小文件复制兜底，24 小时 TTL 回收。
 * 从 FileUtils 拆出，避免大文件继续膨胀；不改动磁盘原文件。
 */
object NamedShareFile {
    /** 规范命名分享目录：位于缓存目录，24 小时 TTL 回收，不能在「清除缓存」时整目录删掉 */
    private const val NAMED_SHARE_DIR = "pjm_named_share"

    /** 分享副本重名时最多尝试的候选名数量，再不行就用 UUID 兜底 */
    private const val MAX_NAMED_FILE_ATTEMPTS = 100

    /** 硬链接不可用时的复制上限：超过该体积不再复制，直接退回原始文件名，避免分享卡顿 */
    private const val MAX_COPY_FALLBACK_BYTES = 256L * 1024 * 1024

    /** 分享副本的文件名长度上限：多数文件系统单段上限 255 字节，留足余量 */
    private const val MAX_SHARE_NAME_LENGTH = 120

    /**
     * 取得一个文件名为规范名、可由 FileProvider 暴露的副本。
     *
     * 先尝试硬链接（同文件系统、零拷贝），失败则对小文件复制兜底；
     * 磁盘原文件始终不改动。大文件无法复制时退回原文件，外部看到的是磁盘原名。
     */
    fun obtain(
        context: Context,
        entity: FileEntity,
    ): File {
        val src = CabinetManager.getFileFromEntity(context, entity)
        if (!src.exists()) return src
        val displayName = FileUtils.normalizedDisplayName(entity)
        // 磁盘名已是规范名（容器或已规范命名的文件）时直接返回
        if (src.name == displayName) return src

        // 显示名要当**文件名**用，必须先清洗：
        // normalizedDisplayName 对音频返回的是 ID3 标题原文，一个写成
        // `../../../databases/x` 的标题会让副本落到 cacheDir 之外（#74）。
        // 清洗规则与 CabinetPaths.safeFileName 一致：去路径分隔符与控制字符、
        // 挡掉 `..`，并截到合理长度。
        val safeName = FileUtils.sanitizeFileNameForShare(displayName)

        val dir = File(context.cacheDir, NAMED_SHARE_DIR)
        runCatching { dir.mkdirs() }
        cleanupOldNamedFiles(dir)

        // 1) 硬链接：零拷贝，与原文件同 inode，删除副本不影响原文件；需要 API 26 及以上
        //    createLink 本身就是原子的：目标已存在时直接失败，**不会覆盖**已有副本。
        //    撞名就换下一个候选名，而不是把对方的副本改写掉。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            for (candidate in namedFileCandidates(dir, safeName)) {
                val link = runCatching { Files.createLink(candidate.toPath(), src.toPath()) }
                if (link.isSuccess) return candidate
                // 候选名已被占用（别的分享用过了）：换下一个，绝不覆盖对方的副本
                if (candidate.exists()) continue
                // 硬链接本身不可用（跨文件系统等）：不必再试下一个名字，直接退回复制兜底
                break
            }
        }
        // 2) 复制兜底：仅限体积适中的文件，避免大文件分享卡顿
        //    目标名先用 createNewFile 原子占住：占不到就换下一个，
        //    绝不覆盖别的分享已经生成的副本（否则接收方可能读到别人的内容）。
        if (src.length() <= MAX_COPY_FALLBACK_BYTES) {
            val reserved = reserveNamedFile(dir, safeName)
            if (reserved != null) {
                // 名字已由本次独占，可以安全写入。
                // 不能用 File.copyTo(overwrite = true)：它会先删掉目标文件再改名，
                // 那一删就把名字释放出去了，别的分享可能抢到同名并被我们覆盖。
                // 直接写进自己占住的那个文件，名字始终属于本次分享。
                val copied =
                    runCatching {
                        src.inputStream().use { input ->
                            reserved.outputStream().use { output -> input.copyTo(output) }
                        }
                    }
                if (copied.isSuccess) return reserved
                // 复制失败：把占位删掉，别留下一个 0 字节的「有效副本」
                reserved.delete()
            }
        }
        // 3) 两种方式都失败时退回原文件，外部看到的仍是磁盘原名
        PjmLogger.w(TAG, "无法生成规范名副本，退回原文件: ${src.name}")
        return src
    }

    /**
     * 把显示名清洗成可安全用作文件名的形式。
     *
     * 显示名来自用户导入时的原始文件名或音频 ID3 标题，**不可信**：
     * 既可能含 `/` `\\` 与控制字符，也可能就是 `..` 或 `../../databases/x`。
     * 直接拿它拼路径会让副本落到目标目录之外。
     *
     * 规则：
     * - 去掉路径分隔符与 Windows 非法字符、去掉控制字符；
     * - 名字整体为 `..`（或 `.`）时替换掉 —— 否则会被当成父目录引用；
     * - 保留扩展名，只截断主名部分；
     * - 清洗后为空时退回一个安全的占位名。
     *
     * 纯函数，便于单测钉住「越界路径被挡」这条不变量。
     */
    fun sanitizeFileName(displayName: String): String {
        val base = displayName.trim()
        if (base.isEmpty()) return "file"
        // 只保留最后一段：路径分隔符之前的内容一律丢掉
        val leaf = base.substringAfterLast('/').substringAfterLast('\\')
        // 非法字符与控制字符一律替换（与 CabinetPaths.safeFileName 同一套规则）
        val cleaned =
            leaf.replace(Regex("[\\u0000-\\u001f:/\\\\*?\"<>|]"), "_").trim()
        // 清洗后可能变成 `.` 或 `..`：它们在路径里有特殊含义，必须挡掉
        if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") return "file"
        // 名字太长时截断主名、保留扩展名：扩展名决定系统怎么识别这个文件
        if (cleaned.length <= MAX_SHARE_NAME_LENGTH) return cleaned
        val dot = cleaned.lastIndexOf('.')
        val stem = if (dot > 0) cleaned.substring(0, dot) else cleaned
        val ext = if (dot > 0) cleaned.substring(dot) else ""
        return stem.take((MAX_SHARE_NAME_LENGTH - ext.length).coerceAtLeast(1)) + ext
    }

    /**
     * 分享副本的候选文件名序列。
     *
     * 先按显示名原样，再依次退让成 `_2`、`_3`……
     * 名字必须以显示名开头，接收方（相册、聊天软件）才认得出这是什么文件；
     * 后缀只是重名或并发时的退让，不是常态。
     */
    private fun namedFileCandidates(
        dir: File,
        displayName: String,
    ): Sequence<File> =
        sequence {
            val dot = displayName.lastIndexOf('.')
            val base = if (dot > 0) displayName.substring(0, dot) else displayName
            val ext = if (dot > 0) displayName.substring(dot) else ""
            yield(File(dir, displayName))
            var n = 2
            while (n <= MAX_NAMED_FILE_ATTEMPTS) {
                yield(File(dir, "${base}_$n$ext"))
                n++
            }
            // 前面的名字全被占满时的兜底：UUID 保证一定能落一个独占名字
            yield(File(dir, "${base}_${UUID.randomUUID()}$ext"))
        }

    /**
     * 原子地占一个还没被占用的副本文件名。
     *
     * createNewFile 底层是 O_EXCL：同一个名字只有一个调用方能占到，
     * 占不到说明已经有别人用过了，换下一个候选名即可。
     * 「先 exists() 再创建」是 check-then-act —— 两次并发分享同名文件会同时拿到
     * 同一个候选名，后一次就会覆盖前一次的副本，接收方可能读到别人的内容。
     *
     * @return 独占的目标文件；候选名全被占死时返回 null
     */
    private fun reserveNamedFile(
        dir: File,
        displayName: String,
    ): File? {
        for (candidate in namedFileCandidates(dir, displayName)) {
            val created = runCatching { candidate.createNewFile() }.getOrDefault(false)
            if (created) return candidate
        }
        return null
    }

    /**
     * 回收超过 24 小时的分享副本。
     *
     * 「清除缓存」刻意**不**删这个目录：分享刚发起时外部应用还在读副本，
     * 删掉会让对方读到半个文件。24 小时的 TTL 既能让副本最终消失，
     * 又不会打断正在进行的分享。
     */
    private fun cleanupOldNamedFiles(dir: File) {
        val now = System.currentTimeMillis()
        dir.listFiles()?.forEach { f ->
            if (now - f.lastModified() > 24 * 60 * 60 * 1000L) runCatching { f.delete() }
        }
    }

    private const val TAG = "FileUtils"
}
